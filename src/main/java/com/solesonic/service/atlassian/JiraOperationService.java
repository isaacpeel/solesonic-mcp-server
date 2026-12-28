package com.solesonic.service.atlassian;

import com.solesonic.mcp.exception.McpToolFailureException;
import com.solesonic.mcp.security.identity.CallerIdentity;
import com.solesonic.model.atlassian.agile.BoardConfiguration;
import com.solesonic.model.atlassian.agile.Boards;
import com.solesonic.model.atlassian.agile.ColumnStatus;
import com.solesonic.model.atlassian.jira.Attachment;
import com.solesonic.model.atlassian.jira.Fields;
import com.solesonic.model.atlassian.jira.JiraIssue;
import com.solesonic.model.atlassian.jira.Transition;
import com.solesonic.model.atlassian.jira.Transitions;
import com.solesonic.model.atlassian.jira.User;
import com.solesonic.model.atlassian.jira.operation.JiraRestPayloads.*;
import com.solesonic.model.atlassian.jira.operation.JiraToolResults.*;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

import static com.solesonic.mcp.config.atlassian.AtlassianConstants.ATLASSIAN_API_WEB_CLIENT;
import static com.solesonic.service.atlassian.AtlassianConstants.*;

/**
 * The Jira REST calls behind the non-interactive {@code jira_*} tools. Every call is made as the caller (the
 * request attribute the Atlassian authorization filter brokers a token for) and every non-2xx answer becomes a
 * {@code JiraException} in {@code AtlassianErrorResponseFilter}. Nothing here asks the user anything: approval
 * happens in the agents before a write is called.
 */
@Service
public class JiraOperationService {
    private static final Logger log = LoggerFactory.getLogger(JiraOperationService.class);

    public static final int MAX_PAGE_SIZE = 50;
    public static final int DEFAULT_PAGE_SIZE = 20;
    public static final int MAX_BULK_ISSUES = 50;

    static final List<String> SUMMARY_FIELDS = List.of("summary", "status", "issuetype", "priority", "assignee",
            "labels", "created", "updated");
    static final String DETAIL_FIELDS = "summary,status,issuetype,priority,assignee,reporter,labels,project,"
            + "description,created,updated,attachment";

    private static final String SEARCH = "search";
    private static final String JQL = "jql";
    private static final String APPROXIMATE_COUNT = "approximate-count";
    private static final String CREATEMETA = "createmeta";
    private static final String ISSUETYPES = "issuetypes";
    private static final String ASSIGNEE = "assignee";
    private static final String COMMENT = "comment";
    private static final String ISSUE_LINK = "issueLink";
    private static final String FIELDS = "fields";
    private static final String STATE = "state";

    private final WebClient webClient;
    private final JiraIssueService jiraIssueService;
    private final JiraAgileService jiraAgileService;
    private final JiraUserService jiraUserService;

    @Value("${solesonic.llm.jira.cloud.id.path}")
    private String cloudIdPath;

    @Value("${jira.url.template}")
    private String jiraUrlTemplate;

    @Value("${solesonic.jira.default-project-id:" + PROJECT_ID + "}")
    private String defaultProjectId;

    public JiraOperationService(@Qualifier(ATLASSIAN_API_WEB_CLIENT) WebClient webClient,
                                JiraIssueService jiraIssueService,
                                JiraAgileService jiraAgileService,
                                JiraUserService jiraUserService) {
        this.webClient = webClient;
        this.jiraIssueService = jiraIssueService;
        this.jiraAgileService = jiraAgileService;
        this.jiraUserService = jiraUserService;
    }

    private String[] api(String... segments) {
        List<String> path = new ArrayList<>(List.of(EX, JIRA, cloudIdPath, REST_PATH, API_PATH, VERSION_PATH));
        path.addAll(List.of(segments));
        return path.toArray(String[]::new);
    }

    private String[] agile(String... segments) {
        List<String> path = new ArrayList<>(List.of(EX, JIRA, cloudIdPath, REST_PATH, AGILE_PATH, AGILE_VERSION_PATH));
        path.addAll(List.of(segments));
        return path.toArray(String[]::new);
    }

    public String url(String issueKey) {
        return jiraUrlTemplate.replace("{key}", issueKey);
    }

    // --- reads ---------------------------------------------------------------------------------------------

    public SearchResult search(CallerIdentity callerIdentity, String jql, Integer maxResults, String nextPageToken) {
        if (StringUtils.isBlank(jql)) {
            throw new McpToolFailureException("jql is required; use a bounded query such as 'project = X ORDER BY updated DESC'");
        }

        int pageSize = Math.clamp(Optional.ofNullable(maxResults).orElse(DEFAULT_PAGE_SIZE), 1, MAX_PAGE_SIZE);
        SearchRequest request = new SearchRequest(jql.strip(), SUMMARY_FIELDS, pageSize, StringUtils.trimToNull(nextPageToken));

        SearchResponse response = webClient.post()
                .uri(builder -> builder.pathSegment(api(SEARCH, JQL)).build())
                .attributes(callerIdentity.requestAttributes())
                .bodyValue(request)
                .exchangeToMono(answer -> answer.bodyToMono(SearchResponse.class))
                .block();

        List<IssueSummary> issues = Optional.ofNullable(response).map(SearchResponse::issues).orElse(List.of()).stream()
                .filter(Objects::nonNull)
                .map(this::summary)
                .toList();

        boolean last = response == null || response.nextPageToken() == null || !Boolean.FALSE.equals(response.isLast());
        Long total = last && nextPageToken == null ? (long) issues.size() : count(callerIdentity, jql);

        log.info("Jira search returned {} issue(s), last page {}", issues.size(), last);

        return new SearchResult(jql.strip(), total, issues, last ? null : response.nextPageToken(), last);
    }

    public Long count(CallerIdentity callerIdentity, String jql) {
        if (StringUtils.isBlank(jql)) {
            throw new McpToolFailureException("jql is required");
        }

        CountResponse response = webClient.post()
                .uri(builder -> builder.pathSegment(api(SEARCH, APPROXIMATE_COUNT)).build())
                .attributes(callerIdentity.requestAttributes())
                .bodyValue(new CountRequest(jql.strip()))
                .exchangeToMono(answer -> answer.bodyToMono(CountResponse.class))
                .block();

        return response == null ? null : response.count();
    }

    IssueSummary summary(JiraIssue issue) {
        Fields fields = issue.fields();

        if (fields == null) {
            return new IssueSummary(issue.key(), null, null, null, null, null, null, List.of(), null, null, url(issue.key()));
        }

        return new IssueSummary(issue.key(),
                fields.summary(),
                fields.status() == null ? null : fields.status().name(),
                fields.issuetype() == null ? null : fields.issuetype().name(),
                fields.priority() == null ? null : fields.priority().name(),
                displayName(fields.assignee()),
                fields.assignee() == null ? null : fields.assignee().accountId(),
                Objects.requireNonNullElse(fields.labels(), List.of()),
                fields.created(),
                fields.updated(),
                url(issue.key()));
    }

    public IssueDetails details(CallerIdentity callerIdentity, String issueKey) {
        String key = requireKey(issueKey);

        JiraIssue issue = webClient.get()
                .uri(builder -> builder.pathSegment(api(ISSUE_PATH, key)).queryParam(FIELDS, DETAIL_FIELDS).build())
                .attributes(callerIdentity.requestAttributes())
                .exchangeToMono(answer -> answer.bodyToMono(JiraIssue.class))
                .block();

        if (issue == null || issue.fields() == null) {
            throw new McpToolFailureException("Jira returned no issue for " + key);
        }

        Fields fields = issue.fields();

        return new IssueDetails(issue.key(),
                fields.summary(),
                fields.status() == null ? null : fields.status().name(),
                fields.issuetype() == null ? null : fields.issuetype().name(),
                fields.priority() == null ? null : fields.priority().name(),
                displayName(fields.assignee()),
                fields.assignee() == null ? null : fields.assignee().accountId(),
                displayName(fields.reporter()),
                Objects.requireNonNullElse(fields.labels(), List.of()),
                fields.project() == null ? null : fields.project().key(),
                Adf.toText(fields.description()),
                fields.created(),
                fields.updated(),
                transitions(callerIdentity, key),
                attachments(fields),
                url(issue.key()));
    }

    private static List<AttachmentSummary> attachments(Fields fields) {
        return Objects.requireNonNullElse(fields.attachment(), List.<Attachment>of()).stream()
                .map(attachment -> new AttachmentSummary(attachment.id(), attachment.filename(), attachment.size(),
                        attachment.created(), displayName(attachment.author())))
                .toList();
    }

    List<TransitionOption> transitions(CallerIdentity callerIdentity, String issueKey) {
        Transitions transitions = jiraIssueService.getTransitions(callerIdentity, issueKey);

        return Optional.ofNullable(transitions).map(Transitions::transitions).orElse(List.of()).stream()
                .map(transition -> new TransitionOption(transition.id(), transition.name(),
                        transition.to() == null ? null : transition.to().name()))
                .toList();
    }

    public ProjectFieldMetadata fieldMetadata(CallerIdentity callerIdentity, String project, String issueType) {
        String projectKeyOrId = StringUtils.defaultIfBlank(project, defaultProjectId).strip();

        CreateMetaIssueTypes types = webClient.get()
                .uri(builder -> builder.pathSegment(api(ISSUE_PATH, CREATEMETA, projectKeyOrId, ISSUETYPES)).build())
                .attributes(callerIdentity.requestAttributes())
                .exchangeToMono(answer -> answer.bodyToMono(CreateMetaIssueTypes.class))
                .block();

        List<IssueTypeMetadata> issueTypes = Optional.ofNullable(types).map(CreateMetaIssueTypes::all).orElse(List.of()).stream()
                .map(type -> new IssueTypeMetadata(type.id(), type.name(), Boolean.TRUE.equals(type.subtask())))
                .toList();

        if (StringUtils.isBlank(issueType)) {
            return new ProjectFieldMetadata(projectKeyOrId, issueTypes, null, List.of());
        }

        String wanted = issueType.strip();
        IssueTypeMetadata chosen = issueTypes.stream()
                .filter(type -> wanted.equalsIgnoreCase(type.name()) || wanted.equals(type.id()))
                .findFirst()
                .orElseThrow(() -> new McpToolFailureException("Project %s has no issue type '%s'. Available: %s"
                        .formatted(projectKeyOrId, wanted, issueTypes.stream().map(IssueTypeMetadata::name).toList())));

        CreateMetaFields fields = webClient.get()
                .uri(builder -> builder.pathSegment(api(ISSUE_PATH, CREATEMETA, projectKeyOrId, ISSUETYPES, chosen.id())).build())
                .attributes(callerIdentity.requestAttributes())
                .exchangeToMono(answer -> answer.bodyToMono(CreateMetaFields.class))
                .block();

        List<FieldMetadata> fieldMetadata = Optional.ofNullable(fields).map(CreateMetaFields::all).orElse(List.of()).stream()
                .map(field -> new FieldMetadata(StringUtils.defaultIfBlank(field.fieldId(), field.key()), field.name(),
                        Boolean.TRUE.equals(field.required()),
                        Optional.ofNullable(field.allowedValues()).orElse(List.of()).stream()
                                .map(value -> new FieldOption(value.id(), StringUtils.defaultIfBlank(value.name(), value.value())))
                                .toList()))
                .toList();

        return new ProjectFieldMetadata(projectKeyOrId, issueTypes, chosen.name(), fieldMetadata);
    }

    public List<AssignableUser> assignableUsers(CallerIdentity callerIdentity, String query) {
        List<User> users = jiraUserService.search(callerIdentity, StringUtils.defaultString(query).strip());

        return users.stream()
                .filter(user -> user != null && StringUtils.isNotBlank(user.accountId()))
                .map(user -> new AssignableUser(user.accountId(), user.displayName(), user.emailAddress()))
                .toList();
    }

    public List<BoardSummary> boards(CallerIdentity callerIdentity) {
        Boards boards = jiraAgileService.listBoards(callerIdentity);

        return Optional.ofNullable(boards).map(Boards::values).orElse(List.of()).stream()
                .map(board -> new BoardSummary(board.id(), board.name(), board.type()))
                .toList();
    }

    public List<SprintSummary> sprints(CallerIdentity callerIdentity, String boardId, String state) {
        String board = requireId(boardId, "boardId");
        String states = StringUtils.defaultIfBlank(state, "active,future").strip().toLowerCase(Locale.ROOT);

        Sprints sprints = webClient.get()
                .uri(builder -> builder.pathSegment(agile(BOARD_PATH, board, SPRINT_PATH)).queryParam(STATE, states).build())
                .attributes(callerIdentity.requestAttributes())
                .exchangeToMono(answer -> answer.bodyToMono(Sprints.class))
                .block();

        return Optional.ofNullable(sprints).map(Sprints::values).orElse(List.of()).stream()
                .map(sprint -> new SprintSummary(sprint.id(), sprint.name(), sprint.state(), sprint.startDate(),
                        sprint.endDate(), sprint.goal()))
                .toList();
    }

    public List<BoardColumnSummary> boardColumns(CallerIdentity callerIdentity, String boardId) {
        BoardConfiguration configuration = jiraAgileService.getBoardConfiguration(callerIdentity, requireId(boardId, "boardId"));

        if (configuration == null || configuration.columnConfig() == null || configuration.columnConfig().columns() == null) {
            return List.of();
        }

        return configuration.columnConfig().columns().stream()
                .filter(Objects::nonNull)
                .map(column -> new BoardColumnSummary(column.name(),
                        Optional.ofNullable(column.statuses()).orElse(List.of()).stream()
                                .filter(Objects::nonNull)
                                .map(ColumnStatus::id)
                                .toList()))
                .toList();
    }

    // --- writes (each called through JiraIdempotencyStore) ------------------------------------------------------

    public WriteResult createIssue(CallerIdentity callerIdentity, String projectKey, String issueType, String summary,
                                   String description, String assigneeAccountId, List<String> labels, String priority,
                                   String parentKey) {
        if (StringUtils.isBlank(summary)) {
            throw new McpToolFailureException("summary is required");
        }

        ProjectReference project = StringUtils.isBlank(projectKey)
                ? new ProjectReference(defaultProjectId, null)
                : new ProjectReference(null, projectKey.strip().toUpperCase(Locale.ROOT));

        IssueCreateFields fields = new IssueCreateFields(project,
                new NameReference(StringUtils.defaultIfBlank(issueType, "Story").strip()),
                summary.strip(),
                StringUtils.isBlank(description) ? null : Adf.fromText(description),
                StringUtils.isBlank(assigneeAccountId) ? null : new AccountReference(assigneeAccountId.strip()),
                labels == null || labels.isEmpty() ? null : labels,
                StringUtils.isBlank(priority) ? null : new NameReference(priority.strip()),
                StringUtils.isBlank(parentKey) ? null : new KeyReference(requireKey(parentKey)));

        CreatedIssue created = webClient.post()
                .uri(builder -> builder.pathSegment(api(ISSUE_PATH)).build())
                .attributes(callerIdentity.requestAttributes())
                .bodyValue(new IssueCreateRequest(fields))
                .exchangeToMono(answer -> answer.bodyToMono(CreatedIssue.class))
                .block();

        if (created == null || StringUtils.isBlank(created.key())) {
            throw new McpToolFailureException("Jira accepted the issue but returned no key");
        }

        log.info("Created Jira issue {}", created.key());

        return write("jira_create_issue", List.of(created.key()), "Created %s: %s".formatted(created.key(), summary.strip()));
    }

    public WriteResult updateIssue(CallerIdentity callerIdentity, String issueKey, String summary, String description,
                                   List<String> labels, String priority) {
        String key = requireKey(issueKey);

        if (StringUtils.isAllBlank(summary, description, priority) && labels == null) {
            throw new McpToolFailureException("Nothing to update: give summary, description, labels or priority");
        }

        IssueUpdateFields fields = new IssueUpdateFields(StringUtils.trimToNull(summary),
                StringUtils.isBlank(description) ? null : Adf.fromText(description),
                labels,
                StringUtils.isBlank(priority) ? null : new NameReference(priority.strip()));

        webClient.put()
                .uri(builder -> builder.pathSegment(api(ISSUE_PATH, key)).build())
                .attributes(callerIdentity.requestAttributes())
                .bodyValue(new IssueUpdateRequest(fields))
                .exchangeToMono(answer -> answer.releaseBody())
                .block();

        return write("jira_update_issue", List.of(key), "Updated " + key);
    }

    public WriteResult assignIssue(CallerIdentity callerIdentity, String issueKey, String accountId) {
        String key = requireKey(issueKey);

        webClient.put()
                .uri(builder -> builder.pathSegment(api(ISSUE_PATH, key, ASSIGNEE)).build())
                .attributes(callerIdentity.requestAttributes())
                .bodyValue(new AssigneeRequest(StringUtils.trimToNull(accountId)))
                .exchangeToMono(answer -> answer.releaseBody())
                .block();

        return write("jira_assign_issue", List.of(key),
                StringUtils.isBlank(accountId) ? "Unassigned " + key : "Assigned " + key);
    }

    public WriteResult transitionIssues(CallerIdentity callerIdentity, List<String> issueKeys, String transition) {
        List<String> keys = requireKeys(issueKeys);

        if (StringUtils.isBlank(transition)) {
            throw new McpToolFailureException("transition is required: a transition id or the name of the target status");
        }

        List<String> moved = new ArrayList<>();
        List<String> failed = new ArrayList<>();

        for (String key : keys) {
            try {
                String transitionId = transitionId(callerIdentity, key, transition.strip());
                jiraIssueService.transitionIssue(callerIdentity, key, transitionId);
                moved.add(key);
            } catch (RuntimeException failure) {
                log.warn("Transition of {} to '{}' failed: {}", key, transition, failure.getMessage());
                failed.add(key + " (" + StringUtils.abbreviate(failure.getMessage(), 160) + ")");
            }
        }

        if (moved.isEmpty()) {
            throw new McpToolFailureException("No issue was transitioned: " + String.join("; ", failed));
        }

        String message = "Moved %d of %d issue(s) to %s".formatted(moved.size(), keys.size(), transition.strip())
                + (failed.isEmpty() ? "" : ". Failed: " + String.join("; ", failed));

        return write("jira_transition_issue", moved, message);
    }

    String transitionId(CallerIdentity callerIdentity, String issueKey, String transition) {
        Transitions transitions = jiraIssueService.getTransitions(callerIdentity, issueKey);
        List<Transition> available = Optional.ofNullable(transitions).map(Transitions::transitions).orElse(List.of());

        return available.stream()
                .filter(option -> transition.equals(option.id())
                        || transition.equalsIgnoreCase(option.name())
                        || (option.to() != null && transition.equalsIgnoreCase(option.to().name())))
                .findFirst()
                .map(Transition::id)
                .orElseThrow(() -> new McpToolFailureException("%s has no transition '%s'. Available: %s"
                        .formatted(issueKey, transition, available.stream().map(Transition::name).toList())));
    }

    public WriteResult addComment(CallerIdentity callerIdentity, String issueKey, String text) {
        String key = requireKey(issueKey);

        if (StringUtils.isBlank(text)) {
            throw new McpToolFailureException("text is required");
        }

        webClient.post()
                .uri(builder -> builder.pathSegment(api(ISSUE_PATH, key, COMMENT)).build())
                .attributes(callerIdentity.requestAttributes())
                .bodyValue(new CommentRequest(Adf.fromText(text)))
                .exchangeToMono(answer -> answer.bodyToMono(CommentResponse.class))
                .block();

        return write("jira_add_comment", List.of(key), "Commented on " + key);
    }

    public WriteResult linkIssues(CallerIdentity callerIdentity, String linkType, String inwardIssueKey, String outwardIssueKey) {
        String inward = requireKey(inwardIssueKey);
        String outward = requireKey(outwardIssueKey);
        String type = StringUtils.defaultIfBlank(linkType, "Relates").strip();

        webClient.post()
                .uri(builder -> builder.pathSegment(api(ISSUE_LINK)).build())
                .attributes(callerIdentity.requestAttributes())
                .bodyValue(new IssueLinkRequest(new NameReference(type), new KeyReference(inward), new KeyReference(outward)))
                .exchangeToMono(answer -> answer.releaseBody())
                .block();

        return write("jira_link_issues", List.of(inward, outward), "Linked %s and %s (%s)".formatted(inward, outward, type));
    }

    public WriteResult moveToSprint(CallerIdentity callerIdentity, String sprintId, List<String> issueKeys) {
        String sprint = requireId(sprintId, "sprintId");
        List<String> keys = requireKeys(issueKeys);

        webClient.post()
                .uri(builder -> builder.pathSegment(agile(SPRINT_PATH, sprint, ISSUE_PATH)).build())
                .attributes(callerIdentity.requestAttributes())
                .bodyValue(new IssueKeysRequest(keys))
                .exchangeToMono(answer -> answer.releaseBody())
                .block();

        return write("jira_move_to_sprint", keys, "Moved %d issue(s) to sprint %s".formatted(keys.size(), sprint));
    }

    public WriteResult moveToBacklog(CallerIdentity callerIdentity, List<String> issueKeys) {
        List<String> keys = requireKeys(issueKeys);

        webClient.post()
                .uri(builder -> builder.pathSegment(agile(BACKLOG_PATH, ISSUE_PATH)).build())
                .attributes(callerIdentity.requestAttributes())
                .bodyValue(new IssueKeysRequest(keys))
                .exchangeToMono(answer -> answer.releaseBody())
                .block();

        return write("jira_move_to_backlog", keys, "Moved %d issue(s) to the backlog".formatted(keys.size()));
    }

    public WriteResult startSprint(CallerIdentity callerIdentity, String sprintId, String startDate, String endDate) {
        String sprint = requireId(sprintId, "sprintId");

        if (StringUtils.isAnyBlank(startDate, endDate)) {
            throw new McpToolFailureException("startDate and endDate (ISO-8601) are required to start a sprint");
        }

        updateSprint(callerIdentity, sprint, new SprintUpdateRequest("active", startDate.strip(), endDate.strip()));

        return write("jira_start_sprint", List.of(), "Started sprint " + sprint);
    }

    public WriteResult completeSprint(CallerIdentity callerIdentity, String sprintId) {
        String sprint = requireId(sprintId, "sprintId");

        updateSprint(callerIdentity, sprint, new SprintUpdateRequest("closed", null, null));

        return write("jira_complete_sprint", List.of(), "Completed sprint " + sprint);
    }

    private void updateSprint(CallerIdentity callerIdentity, String sprintId, SprintUpdateRequest request) {
        webClient.post()
                .uri(builder -> builder.pathSegment(agile(SPRINT_PATH, sprintId)).build())
                .attributes(callerIdentity.requestAttributes())
                .bodyValue(request)
                .exchangeToMono(answer -> answer.releaseBody())
                .block();
    }

    public WriteResult deleteIssue(CallerIdentity callerIdentity, String issueKey) {
        String key = requireKey(issueKey);

        jiraIssueService.delete(callerIdentity, key);

        return new WriteResult("jira_delete_issue", List.of(key), "Deleted " + key, List.of(), false);
    }

    // --- helpers -------------------------------------------------------------------------------------------------

    private WriteResult write(String operation, List<String> issueKeys, String message) {
        return new WriteResult(operation, List.copyOf(issueKeys), message, issueKeys.stream().map(this::url).toList(), false);
    }

    private static String displayName(User user) {
        return user == null ? null : StringUtils.defaultIfBlank(user.displayName(), user.accountId());
    }

    static String requireKey(String issueKey) {
        String key = StringUtils.strip(issueKey);

        if (key == null || !key.matches("[A-Za-z][A-Za-z0-9_]*-\\d+")) {
            throw new McpToolFailureException("'%s' is not a Jira issue key (like PROJ-42)".formatted(issueKey));
        }

        return key.toUpperCase(Locale.ROOT);
    }

    static List<String> requireKeys(List<String> issueKeys) {
        if (issueKeys == null || issueKeys.isEmpty()) {
            throw new McpToolFailureException("issueKeys is required: at least one issue key");
        }

        if (issueKeys.size() > MAX_BULK_ISSUES) {
            throw new McpToolFailureException("At most %d issues per call".formatted(MAX_BULK_ISSUES));
        }

        return issueKeys.stream().map(JiraOperationService::requireKey).distinct().toList();
    }

    static String requireId(String id, String name) {
        String value = StringUtils.strip(id);

        if (value == null || !value.matches("\\d{1,18}")) {
            throw new McpToolFailureException("%s must be a numeric Jira id, not '%s'".formatted(name, id));
        }

        return value;
    }
}
