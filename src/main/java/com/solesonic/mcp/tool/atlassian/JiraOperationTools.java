package com.solesonic.mcp.tool.atlassian;

import com.solesonic.mcp.security.identity.CallerIdentity;
import com.solesonic.model.atlassian.jira.operation.JiraToolResults.*;
import com.solesonic.service.atlassian.JiraAttachmentService;
import com.solesonic.service.atlassian.JiraIdempotencyStore;
import com.solesonic.service.atlassian.JiraOperationService;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * The Jira tools: small, non-interactive operations for the Jira agents in solesonic-agents, which plan, draft and
 * get the user's approval before they call a write. Nothing here elicits. Every write takes an
 * {@code idempotencyKey} (the agents pass the approval's interrupt id), so a repeated call returns the first
 * result instead of writing twice.
 * <p>
 * llm-api never offers these tools to its chat model: the only way to write to Jira from chat is through an
 * agent's approval step.
 */
@Service
public class JiraOperationTools {

    public static final String JIRA_SEARCH = "jira_search";
    public static final String JIRA_COUNT = "jira_count";
    public static final String JIRA_GET_ISSUE = "jira_get_issue";
    public static final String JIRA_FIELD_METADATA = "jira_field_metadata";
    public static final String JIRA_ASSIGNABLE_USERS = "jira_assignable_users";
    public static final String JIRA_BOARDS = "jira_boards";
    public static final String JIRA_SPRINTS = "jira_sprints";
    public static final String JIRA_BOARD_COLUMNS = "jira_board_columns";
    public static final String JIRA_CREATE_ISSUE = "jira_create_issue";
    public static final String JIRA_UPDATE_ISSUE = "jira_update_issue";
    public static final String JIRA_ASSIGN_ISSUE = "jira_assign_issue";
    public static final String JIRA_TRANSITION_ISSUE = "jira_transition_issue";
    public static final String JIRA_ADD_COMMENT = "jira_add_comment";
    public static final String JIRA_ADD_ATTACHMENT = "jira_add_attachment";
    public static final String JIRA_DELETE_ATTACHMENT = "jira_delete_attachment";
    public static final String JIRA_LINK_ISSUES = "jira_link_issues";
    public static final String JIRA_MOVE_TO_SPRINT = "jira_move_to_sprint";
    public static final String JIRA_MOVE_TO_BACKLOG = "jira_move_to_backlog";
    public static final String JIRA_START_SPRINT = "jira_start_sprint";
    public static final String JIRA_COMPLETE_SPRINT = "jira_complete_sprint";
    public static final String JIRA_DELETE_ISSUE = "jira_delete_issue";

    private static final String READ = "hasAuthority('ROLE_MCP-JIRA-READ')";
    private static final String WRITE = "hasAuthority('ROLE_MCP-JIRA-WRITE')";
    private static final String DELETE = "hasAuthority('ROLE_MCP-JIRA-DELETE')";

    private static final String IDEMPOTENCY_KEY = "A unique key for this one write (the approval's interrupt id). "
            + "Calling again with the same key returns the first result and writes nothing.";
    private static final String ISSUE_KEY = "The issue key, like PROJ-42.";
    private static final String ISSUE_KEYS = "The issue keys, like [\"PROJ-42\", \"PROJ-43\"]; at most 50.";

    private final JiraOperationService jiraOperationService;
    private final JiraAttachmentService jiraAttachmentService;
    private final JiraIdempotencyStore idempotencyStore;

    public JiraOperationTools(JiraOperationService jiraOperationService, JiraAttachmentService jiraAttachmentService,
                              JiraIdempotencyStore idempotencyStore) {
        this.jiraOperationService = jiraOperationService;
        this.jiraAttachmentService = jiraAttachmentService;
        this.idempotencyStore = idempotencyStore;
    }

    // --- reads ---------------------------------------------------------------------------------------------

    @PreAuthorize(READ)
    @McpTool(name = JIRA_SEARCH, description = "Searches Jira issues with JQL and returns compact issue records, one page at a time.")
    public SearchResult search(
            @McpToolParam(description = "The JQL query, e.g. 'project = PROJ AND assignee = currentUser() ORDER BY updated DESC'.") String jql,
            @McpToolParam(required = false, description = "Issues per page, 1 to 50 (default 20).") Integer maxResults,
            @McpToolParam(required = false, description = "The nextPageToken of the previous page, for the next one.") String nextPageToken) {
        return jiraOperationService.search(CallerIdentity.requireCurrent(), jql, maxResults, nextPageToken);
    }

    @PreAuthorize(READ)
    @McpTool(name = JIRA_COUNT, description = "Counts the Jira issues a JQL query matches (Jira's approximate count).")
    public Long count(@McpToolParam(description = "The JQL query.") String jql) {
        return jiraOperationService.count(CallerIdentity.requireCurrent(), jql);
    }

    @PreAuthorize(READ)
    @McpTool(name = JIRA_GET_ISSUE, description = "Gets one Jira issue: its fields, its description as text, its attachments and the transitions available from its status.")
    public IssueDetails getIssue(@McpToolParam(description = ISSUE_KEY) String issueKey) {
        return jiraOperationService.details(CallerIdentity.requireCurrent(), issueKey);
    }

    @PreAuthorize(READ)
    @McpTool(name = JIRA_FIELD_METADATA, description = "The issue types of a project and, for one issue type, its fields: which are required and their allowed values.")
    public ProjectFieldMetadata fieldMetadata(
            @McpToolParam(required = false, description = "The project key or id; the default project when omitted.") String project,
            @McpToolParam(required = false, description = "An issue type name or id, e.g. Story; omit to list the issue types only.") String issueType) {
        return jiraOperationService.fieldMetadata(CallerIdentity.requireCurrent(), project, issueType);
    }

    @PreAuthorize(READ)
    @McpTool(name = JIRA_ASSIGNABLE_USERS, description = "Users who can be assigned issues in the default project, matching a name or email.")
    public List<AssignableUser> assignableUsers(
            @McpToolParam(required = false, description = "A name, username or email to match; empty lists the first page.") String query) {
        return jiraOperationService.assignableUsers(CallerIdentity.requireCurrent(), query);
    }

    @PreAuthorize(READ)
    @McpTool(name = JIRA_BOARDS, description = "The Jira boards the user can see.")
    public List<BoardSummary> boards() {
        return jiraOperationService.boards(CallerIdentity.requireCurrent());
    }

    @PreAuthorize(READ)
    @McpTool(name = JIRA_SPRINTS, description = "The sprints of a board, by state.")
    public List<SprintSummary> sprints(
            @McpToolParam(description = "The numeric board id.") String boardId,
            @McpToolParam(required = false, description = "Comma-separated states: active, future, closed (default active,future).") String state) {
        return jiraOperationService.sprints(CallerIdentity.requireCurrent(), boardId, state);
    }

    @PreAuthorize(READ)
    @McpTool(name = JIRA_BOARD_COLUMNS, description = "A board's columns and the status ids each one shows.")
    public List<BoardColumnSummary> boardColumns(@McpToolParam(description = "The numeric board id.") String boardId) {
        return jiraOperationService.boardColumns(CallerIdentity.requireCurrent(), boardId);
    }

    // --- writes --------------------------------------------------------------------------------------------

    @PreAuthorize(WRITE)
    @McpTool(name = JIRA_CREATE_ISSUE, description = "Creates a Jira issue from ready-made fields. Does not draft or ask anything.")
    public WriteResult createIssue(
            @McpToolParam(description = IDEMPOTENCY_KEY) String idempotencyKey,
            @McpToolParam(description = "The issue's summary (title).") String summary,
            @McpToolParam(required = false, description = "The project key; the default project when omitted.") String projectKey,
            @McpToolParam(required = false, description = "The issue type name (default Story).") String issueType,
            @McpToolParam(required = false, description = "The description as plain text; blank lines separate paragraphs, '- ' lines are bullets.") String description,
            @McpToolParam(required = false, description = "The assignee's Jira account id.") String assigneeAccountId,
            @McpToolParam(required = false, description = "Labels.") List<String> labels,
            @McpToolParam(required = false, description = "The priority name, e.g. High.") String priority,
            @McpToolParam(required = false, description = "The parent (epic or story) key, for a child issue.") String parentKey) {
        CallerIdentity caller = CallerIdentity.requireCurrent();
        return idempotencyStore.once(caller, idempotencyKey, () -> jiraOperationService.createIssue(caller, projectKey,
                issueType, summary, description, assigneeAccountId, labels, priority, parentKey));
    }

    @PreAuthorize(WRITE)
    @McpTool(name = JIRA_UPDATE_ISSUE, description = "Changes an issue's summary, description, labels or priority; fields not given are left unchanged.")
    public WriteResult updateIssue(
            @McpToolParam(description = IDEMPOTENCY_KEY) String idempotencyKey,
            @McpToolParam(description = ISSUE_KEY) String issueKey,
            @McpToolParam(required = false, description = "The new summary.") String summary,
            @McpToolParam(required = false, description = "The new description as plain text.") String description,
            @McpToolParam(required = false, description = "The new full list of labels.") List<String> labels,
            @McpToolParam(required = false, description = "The new priority name.") String priority) {
        CallerIdentity caller = CallerIdentity.requireCurrent();
        return idempotencyStore.once(caller, idempotencyKey,
                () -> jiraOperationService.updateIssue(caller, issueKey, summary, description, labels, priority));
    }

    @PreAuthorize(WRITE)
    @McpTool(name = JIRA_ASSIGN_ISSUE, description = "Assigns an issue to a user, or unassigns it.")
    public WriteResult assignIssue(
            @McpToolParam(description = IDEMPOTENCY_KEY) String idempotencyKey,
            @McpToolParam(description = ISSUE_KEY) String issueKey,
            @McpToolParam(required = false, description = "The assignee's Jira account id; omit to unassign.") String accountId) {
        CallerIdentity caller = CallerIdentity.requireCurrent();
        return idempotencyStore.once(caller, idempotencyKey, () -> jiraOperationService.assignIssue(caller, issueKey, accountId));
    }

    @PreAuthorize(WRITE)
    @McpTool(name = JIRA_TRANSITION_ISSUE, description = "Moves issues to another status through the workflow transition with that name or id.")
    public WriteResult transitionIssue(
            @McpToolParam(description = IDEMPOTENCY_KEY) String idempotencyKey,
            @McpToolParam(description = ISSUE_KEYS) List<String> issueKeys,
            @McpToolParam(description = "The transition id, or the name of the transition or of its target status, e.g. Done.") String transition) {
        CallerIdentity caller = CallerIdentity.requireCurrent();
        return idempotencyStore.once(caller, idempotencyKey,
                () -> jiraOperationService.transitionIssues(caller, issueKeys, transition));
    }

    @PreAuthorize(WRITE)
    @McpTool(name = JIRA_ADD_COMMENT, description = "Adds a comment to an issue.")
    public WriteResult addComment(
            @McpToolParam(description = IDEMPOTENCY_KEY) String idempotencyKey,
            @McpToolParam(description = ISSUE_KEY) String issueKey,
            @McpToolParam(description = "The comment as plain text.") String text) {
        CallerIdentity caller = CallerIdentity.requireCurrent();
        return idempotencyStore.once(caller, idempotencyKey, () -> jiraOperationService.addComment(caller, issueKey, text));
    }

    @PreAuthorize(WRITE)
    @McpTool(name = JIRA_LINK_ISSUES, description = "Links two issues, e.g. 'PROJ-1 blocks PROJ-2' is type Blocks, inward PROJ-2, outward PROJ-1.")
    public WriteResult linkIssues(
            @McpToolParam(description = IDEMPOTENCY_KEY) String idempotencyKey,
            @McpToolParam(description = "The inward issue key.") String inwardIssueKey,
            @McpToolParam(description = "The outward issue key.") String outwardIssueKey,
            @McpToolParam(required = false, description = "The link type name: Relates (default), Blocks, Duplicate, Cloners.") String linkType) {
        CallerIdentity caller = CallerIdentity.requireCurrent();
        return idempotencyStore.once(caller, idempotencyKey,
                () -> jiraOperationService.linkIssues(caller, linkType, inwardIssueKey, outwardIssueKey));
    }

    @PreAuthorize(WRITE)
    @McpTool(name = JIRA_MOVE_TO_SPRINT, description = "Moves issues into a sprint.")
    public WriteResult moveToSprint(
            @McpToolParam(description = IDEMPOTENCY_KEY) String idempotencyKey,
            @McpToolParam(description = "The numeric sprint id.") String sprintId,
            @McpToolParam(description = ISSUE_KEYS) List<String> issueKeys) {
        CallerIdentity caller = CallerIdentity.requireCurrent();
        return idempotencyStore.once(caller, idempotencyKey, () -> jiraOperationService.moveToSprint(caller, sprintId, issueKeys));
    }

    @PreAuthorize(WRITE)
    @McpTool(name = JIRA_MOVE_TO_BACKLOG, description = "Moves issues out of their sprint into the backlog.")
    public WriteResult moveToBacklog(
            @McpToolParam(description = IDEMPOTENCY_KEY) String idempotencyKey,
            @McpToolParam(description = ISSUE_KEYS) List<String> issueKeys) {
        CallerIdentity caller = CallerIdentity.requireCurrent();
        return idempotencyStore.once(caller, idempotencyKey, () -> jiraOperationService.moveToBacklog(caller, issueKeys));
    }

    @PreAuthorize(WRITE)
    @McpTool(name = JIRA_START_SPRINT, description = "Starts a future sprint (needs Jira's sprint management permission).")
    public WriteResult startSprint(
            @McpToolParam(description = IDEMPOTENCY_KEY) String idempotencyKey,
            @McpToolParam(description = "The numeric sprint id.") String sprintId,
            @McpToolParam(description = "The start date, ISO-8601, e.g. 2026-12-21T09:00:00.000Z.") String startDate,
            @McpToolParam(description = "The end date, ISO-8601.") String endDate) {
        CallerIdentity caller = CallerIdentity.requireCurrent();
        return idempotencyStore.once(caller, idempotencyKey,
                () -> jiraOperationService.startSprint(caller, sprintId, startDate, endDate));
    }

    @PreAuthorize(WRITE)
    @McpTool(name = JIRA_COMPLETE_SPRINT, description = "Completes an active sprint (needs Jira's sprint management permission).")
    public WriteResult completeSprint(
            @McpToolParam(description = IDEMPOTENCY_KEY) String idempotencyKey,
            @McpToolParam(description = "The numeric sprint id.") String sprintId) {
        CallerIdentity caller = CallerIdentity.requireCurrent();
        return idempotencyStore.once(caller, idempotencyKey, () -> jiraOperationService.completeSprint(caller, sprintId));
    }

    @PreAuthorize(WRITE)
    @McpTool(name = JIRA_ADD_ATTACHMENT, description = "Attaches one file from the user's chat to an issue. Call once per file.")
    public WriteResult addAttachment(
            @McpToolParam(description = IDEMPOTENCY_KEY) String idempotencyKey,
            @McpToolParam(description = ISSUE_KEY) String issueKey,
            @McpToolParam(description = "The chat attachment's id (a UUID), not a Jira id.") String attachmentId) {
        CallerIdentity caller = CallerIdentity.requireCurrent();
        return idempotencyStore.once(caller, idempotencyKey, () -> jiraAttachmentService.add(caller, issueKey, attachmentId));
    }

    @PreAuthorize(WRITE)
    @McpTool(name = JIRA_DELETE_ATTACHMENT, description = "Removes an attachment the user added from an issue. Permanent; someone else's is refused.")
    public WriteResult deleteAttachment(
            @McpToolParam(description = IDEMPOTENCY_KEY) String idempotencyKey,
            @McpToolParam(description = ISSUE_KEY) String issueKey,
            @McpToolParam(description = "The attachment's numeric Jira id, from jira_get_issue.") String attachmentId) {
        CallerIdentity caller = CallerIdentity.requireCurrent();
        return idempotencyStore.once(caller, idempotencyKey, () -> jiraAttachmentService.delete(caller, issueKey, attachmentId));
    }

    @PreAuthorize(DELETE)
    @McpTool(name = JIRA_DELETE_ISSUE, description = "Deletes an issue. Permanent.")
    public WriteResult deleteIssue(
            @McpToolParam(description = IDEMPOTENCY_KEY) String idempotencyKey,
            @McpToolParam(description = ISSUE_KEY) String issueKey) {
        CallerIdentity caller = CallerIdentity.requireCurrent();
        return idempotencyStore.once(caller, idempotencyKey, () -> jiraOperationService.deleteIssue(caller, issueKey));
    }
}
