package com.solesonic.model.atlassian.jira.operation;

import java.util.List;

/**
 * What the {@code jira_*} operation tools return: compact records with only what an agent needs to plan, draft or
 * report, so a search of fifty issues stays small.
 */
public final class JiraToolResults {

    private JiraToolResults() {
    }

    /** One issue in a search result. */
    public record IssueSummary(String key,
                               String summary,
                               String status,
                               String issueType,
                               String priority,
                               String assignee,
                               String assigneeAccountId,
                               List<String> labels,
                               String created,
                               String updated,
                               String url) {
    }

    public record SearchResult(String jql, Long total, List<IssueSummary> issues, String nextPageToken, boolean isLast) {
    }

    public record TransitionOption(String id, String name, String toStatus) {
    }

    /** A file on an issue; {@code size} is in bytes and {@code author} is a display name. */
    public record AttachmentSummary(String id, String fileName, Long size, String created, String author) {
    }

    /** One issue with its description as plain text, its files and the transitions available from its status. */
    public record IssueDetails(String key,
                               String summary,
                               String status,
                               String issueType,
                               String priority,
                               String assignee,
                               String assigneeAccountId,
                               String reporter,
                               List<String> labels,
                               String project,
                               String description,
                               String created,
                               String updated,
                               List<TransitionOption> transitions,
                               List<AttachmentSummary> attachments,
                               String url) {
    }

    public record FieldOption(String id, String name) {
    }

    public record FieldMetadata(String fieldId, String name, boolean required, List<FieldOption> allowedValues) {
    }

    public record IssueTypeMetadata(String id, String name, boolean subtask) {
    }

    /** The issue types of a project, and the fields of the one asked for (empty when none was named). */
    public record ProjectFieldMetadata(String project, List<IssueTypeMetadata> issueTypes, String issueType, List<FieldMetadata> fields) {
    }

    public record AssignableUser(String accountId, String displayName, String emailAddress) {
    }

    public record BoardSummary(Integer id, String name, String type) {
    }

    public record SprintSummary(Long id, String name, String state, String startDate, String endDate, String goal) {
    }

    public record BoardColumnSummary(String name, List<String> statusIds) {
    }

    /**
     * The outcome of a write. {@code replayed} is true when the idempotency key had already been used and this is
     * the first call's result, returned again without writing anything.
     */
    public record WriteResult(String operation, List<String> issueKeys, String message, List<String> urls, boolean replayed) {

        public WriteResult asReplayed() {
            return new WriteResult(operation, issueKeys, message, urls, true);
        }
    }
}
