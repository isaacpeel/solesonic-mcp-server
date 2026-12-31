package com.solesonic.mcp.tool.woodpecker;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.solesonic.mcp.exception.McpToolFailureException;
import com.solesonic.mcp.exception.woodpecker.WoodpeckerFailureException;
import com.solesonic.model.woodpecker.WoodpeckerToolResults.StartResult;
import com.solesonic.service.woodpecker.DeployAudit;
import com.solesonic.service.woodpecker.WoodpeckerPipelineCatalog.Pipeline;
import com.solesonic.service.woodpecker.WoodpeckerPipelineCatalog.Selection;
import com.solesonic.service.woodpecker.WoodpeckerService;
import com.solesonic.service.woodpecker.WoodpeckerService.Decision;
import com.solesonic.service.woodpecker.WoodpeckerService.DeployRequest;
import com.solesonic.service.woodpecker.WoodpeckerService.Outcome;
import com.solesonic.service.woodpecker.WoodpeckerService.StartAttempt;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.context.McpSyncRequestContext;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.lang.reflect.Method;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WoodpeckerToolsTest {

    private static final UUID USER = UUID.randomUUID();
    private static final DeployRequest UI = new DeployRequest("solesonic-llm-ui", null, null);
    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

    private final WoodpeckerService service = mock(WoodpeckerService.class);
    private final DeployApproval approval = mock(DeployApproval.class);
    private final McpSyncRequestContext context = mock(McpSyncRequestContext.class);
    private final WoodpeckerTools tools = new WoodpeckerTools(service, approval);
    private final Logger auditLogger = (Logger) LoggerFactory.getLogger(DeployAudit.LOGGER);
    private final ListAppender<ILoggingEvent> audit = new ListAppender<>();

    @BeforeEach
    void signIn() {
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(Jwt.withTokenValue("token")
                .header("alg", "none").subject(USER.toString()).build()));
        when(context.requestMeta()).thenReturn(Map.of("solesonic/timeZone", "Europe/Berlin"));
        audit.start();
        auditLogger.addAppender(audit);
    }

    @AfterEach
    void signOut() {
        auditLogger.detachAppender(audit);
        SecurityContextHolder.clearContext();
    }

    private String auditLine() {
        assertEquals(1, audit.list.size());
        return audit.list.getFirst().getFormattedMessage();
    }

    @Test
    void everyToolNeedsTheDeployRole() {
        List<Method> methods = Arrays.stream(WoodpeckerTools.class.getDeclaredMethods())
                .filter(method -> method.isAnnotationPresent(McpTool.class))
                .toList();

        assertEquals(3, methods.size());
        for (Method method : methods) {
            assertEquals("hasAuthority('ROLE_MCP-DEPLOY-ADMIN')", method.getAnnotation(PreAuthorize.class).value());
        }
    }

    @ParameterizedTest
    @EnumSource(value = Outcome.class, names = "UNKNOWN", mode = EnumSource.Mode.EXCLUDE)
    void everyStartLeavesOneAuditLine_andUsesTheCallersZone(Outcome outcome) {
        StartResult result = new StartResult(outcome == Outcome.STARTED, 1, "solesonic-agents", List.of("nba-agent"), 80L,
                "pending", null, "main", null, null, "message");
        when(service.start(eq(List.of(new DeployRequest("nba", null, "main"), UI)), eq(USER), eq(BERLIN), any())).thenReturn(new StartAttempt(outcome, result));

        assertEquals(result, tools.startPipeline(context, "nba", null, "main", List.of(UI)));
        assertEquals("action=woodpecker_start_pipeline user=" + USER + " pipeline=\"solesonic-agents\" agents=\"nba-agent\" branch=\"main\" run=80 outcome="
                + outcome.name().toLowerCase(Locale.ROOT), auditLine());
    }

    @Test
    void anUnconfirmedStartIsAuditedAsUnknown_withWhatWasApproved() {
        Selection selection = new Selection(new Pipeline(1, "solesonic-agents", "main", List.of("nba-agent")), List.of("nba-agent"));
        when(approval.ask(context, List.of(selection))).thenReturn(Decision.APPROVED);
        when(service.start(any(), any(), any(), any())).thenAnswer(call -> {
            assertEquals(Decision.APPROVED, call.<Function<List<Selection>, Decision>>getArgument(3).apply(List.of(selection)));
            throw WoodpeckerFailureException.notConfirmed();
        });

        assertThrows(WoodpeckerFailureException.class, () -> tools.startPipeline(context, "nba", null, null, null));
        assertTrue(auditLine().endsWith("pipeline=\"solesonic-agents\" agents=\"nba-agent\" branch=\"main\" run=null outcome=unknown"), auditLine());
    }

    @Test
    void theAuditLineCantBeForged_andAnUnexpectedFailureLeaksNothing() {
        when(service.start(any(), any(), any(), any())).thenThrow(new IllegalStateException("redis://secret"));

        McpToolFailureException failure = assertThrows(McpToolFailureException.class,
                () -> tools.startPipeline(context, "a\"\nb", List.of("c\r\"d"), "2\n\"1", null));

        assertFalse(failure.getMessage().contains("secret"));
        assertTrue(auditLine().endsWith("pipeline=\"ab\" agents=\"cd\" branch=\"21\" run=null outcome=failed"), auditLine());
    }

    @Test
    void aStatusUsesTheCallersZone_andLeavesNoAuditLine() {
        tools.getPipelineStatus(context, "7", null);

        tools.getRun(context, 1L, 80L);

        verify(service).status("7", null, BERLIN);
        verify(service).progress(1, 80, BERLIN);
        assertTrue(audit.list.isEmpty());
    }
}
