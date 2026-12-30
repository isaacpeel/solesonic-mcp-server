package com.solesonic.mcp.tool.woodpecker;

import com.solesonic.mcp.exception.McpToolFailureException;
import com.solesonic.mcp.exception.woodpecker.WoodpeckerFailureException;
import com.solesonic.mcp.exception.woodpecker.WoodpeckerFailureException.Kind;
import com.solesonic.mcp.security.AdminToolListFilter;
import com.solesonic.mcp.security.identity.CallerIdentity;
import com.solesonic.mcp.tool.general.CallerTimeZone;
import com.solesonic.model.woodpecker.WoodpeckerToolResults.RunProgress;
import com.solesonic.model.woodpecker.WoodpeckerToolResults.StartResult;
import com.solesonic.model.woodpecker.WoodpeckerToolResults.StatusResult;
import com.solesonic.service.woodpecker.WoodpeckerPipelineCatalog.Selection;
import com.solesonic.service.woodpecker.WoodpeckerService;
import com.solesonic.service.woodpecker.WoodpeckerService.Outcome;
import com.solesonic.service.woodpecker.WoodpeckerService.StartAttempt;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.ai.mcp.annotation.context.McpSyncRequestContext;
import org.springframework.ai.mcp.annotation.context.MetaProvider;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Starts and checks Woodpecker deploys, for administrators. All callers share one Woodpecker token, so the audit line is
 * what records who asked. The start tool asks the user for approval itself ({@link DeployApproval}).
 */
@Service
public class WoodpeckerTools {
    private static final Logger log = LoggerFactory.getLogger(WoodpeckerTools.class);

    /** Not {@code security.audit}, which fail2ban parses. */
    static final String AUDIT_LOGGER = "woodpecker.audit";
    private static final Logger auditLog = LoggerFactory.getLogger(AUDIT_LOGGER);
    private static final int MAX_AUDIT_VALUE = 400;

    public static final String WOODPECKER_START_PIPELINE = "woodpecker_start_pipeline";
    public static final String WOODPECKER_GET_PIPELINE_STATUS = "woodpecker_get_pipeline_status";

    /** For llm-api's progress card. llm-api doesn't offer it to its chat model. */
    public static final String WOODPECKER_GET_RUN = "woodpecker_get_run";

    private static final String DEPLOY_ADMIN = "hasAuthority('ROLE_MCP-DEPLOY-ADMIN')";

    private static final String PIPELINE = "The pipeline's name, such as solesonic-llm-api, or its numeric id, or the name of an agent, such as nba-agent.";

    /** Information for clients, except for the first key: {@link AdminToolListFilter} hides the tool by it. */
    public static class AdminOnly implements MetaProvider {
        @Override
        public Map<String, Object> getMeta() {
            return Map.of(AdminToolListFilter.ADMIN_ONLY, true, "solesonic/requiredRole", "mcp-deploy-admin");
        }
    }

    private final WoodpeckerService woodpeckerService;
    private final DeployApproval deployApproval;

    public WoodpeckerTools(WoodpeckerService woodpeckerService, DeployApproval deployApproval) {
        this.woodpeckerService = woodpeckerService;
        this.deployApproval = deployApproval;
    }

    @PreAuthorize(DEPLOY_ADMIN)
    @McpTool(name = WOODPECKER_START_PIPELINE, metaProvider = AdminOnly.class,
            description = "Starts a deploy to production: the latest pushed commit of the branch the user names or, without one, of the working branch, which is looked up: the highest version branch, such as 2.1.1, or main. So never ask which branch to deploy. Call it only when the user's own message asks for a deploy. It shows the user an approval card and waits for the answer, so don't ask for confirmation first. started says whether a deploy was started; a started one isn't finished yet.")
    public StartResult startPipeline(
            McpSyncRequestContext context,
            @McpToolParam(description = PIPELINE) String pipeline,
            @McpToolParam(required = false, description = "Only for solesonic-agents: the names of the agents to deploy. Use [\"all\"] only when the user asks for all agents.") List<String> agents,
            @McpToolParam(required = false, description = "The branch to deploy, only when the user names one, such as 2.1.1. Leave it out otherwise.") String branch) {
        CallerIdentity caller = CallerIdentity.requireCurrent();
        Outcome outcome = Outcome.FAILED;
        String auditedPipeline = pipeline;
        List<String> auditedAgents = agents;
        String auditedBranch = branch;
        Long run = null;
        Selection[] asked = new Selection[1];

        try {
            StartAttempt attempt = woodpeckerService.start(pipeline, agents, branch, CallerTimeZone.of(context), selection -> {
                asked[0] = selection;
                return deployApproval.ask(context, selection);
            });

            outcome = attempt.outcome();
            auditedPipeline = attempt.result().name();
            auditedAgents = attempt.result().agents();
            auditedBranch = attempt.result().branch();
            run = attempt.result().run();
            return attempt.result();
        } catch (RuntimeException failure) {
            if (asked[0] != null) {
                auditedPipeline = asked[0].pipeline().name();
                auditedAgents = asked[0].agents();
                auditedBranch = asked[0].pipeline().branch();
            }

            if (failure instanceof WoodpeckerFailureException woodpeckerFailure) {
                outcome = woodpeckerFailure.kind() == Kind.UNKNOWN ? Outcome.UNKNOWN : Outcome.FAILED;
                throw woodpeckerFailure;
            }

            log.error("A deploy could not be started", failure);
            throw new McpToolFailureException("izzy-bot couldn't start the deploy because of an error of its own. Nothing was started.");
        } finally {
            auditLog.info("action={} user={} pipeline=\"{}\" agents=\"{}\" branch=\"{}\" run={} outcome={}", WOODPECKER_START_PIPELINE,
                    caller.userId(), auditValue(auditedPipeline),
                    auditValue(auditedAgents == null ? null : String.join(",", auditedAgents)), auditValue(auditedBranch), run,
                    outcome.name().toLowerCase(Locale.ROOT));
        }
    }

    @PreAuthorize(DEPLOY_ADMIN)
    @McpTool(name = WOODPECKER_GET_PIPELINE_STATUS, metaProvider = AdminOnly.class,
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false),
            description = "Gets the state of a deploy pipeline's latest run and when it was last updated. The state is created, pending, running, success, failure, killed, canceled, skipped, error, blocked or declined. For solesonic-agents it also gives each agent's own state and, for named agents, the latest run of each.")
    public StatusResult getPipelineStatus(
            McpSyncRequestContext context,
            @McpToolParam(description = PIPELINE) String pipeline,
            @McpToolParam(required = false, description = "Only for solesonic-agents: the names of the agents asked about. Leave it out for the latest run.") List<String> agents) {
        return woodpeckerService.status(pipeline, agents, CallerTimeZone.of(context));
    }

    @PreAuthorize(DEPLOY_ADMIN)
    @McpTool(name = WOODPECKER_GET_RUN, metaProvider = AdminOnly.class,
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false),
            description = "Gets the progress of one run of a deploy pipeline, for a progress display: its state, the share of its steps that are done, what it is doing and each agent's state.")
    public RunProgress getRun(
            McpSyncRequestContext context,
            @McpToolParam(description = "The pipeline's numeric id.") Long id,
            @McpToolParam(description = "The run's number.") Long run) {
        return woodpeckerService.progress(id, run, CallerTimeZone.of(context));
    }

    /** Callers choose these values, so none may start a new line or close its quotes. */
    private static String auditValue(String value) {
        return StringUtils.abbreviate(
                StringUtils.defaultString(value).replaceAll("[\\p{Cntrl}\\u0085\\u2028\\u2029\"]", ""), MAX_AUDIT_VALUE);
    }
}
