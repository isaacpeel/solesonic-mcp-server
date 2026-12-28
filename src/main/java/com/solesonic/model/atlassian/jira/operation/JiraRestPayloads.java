package com.solesonic.model.atlassian.jira.operation;

import com.solesonic.model.atlassian.jira.Description;
import com.solesonic.model.atlassian.jira.JiraIssue;

import java.util.List;

/**
 * The request and response bodies of the Jira REST calls behind the {@code jira_*} operation tools that the older
 * models in this package don't cover. Typed records only: every field the tools send or read is named here.
 */
public final class JiraRestPayloads {

    private JiraRestPayloads() {
    }

    /** {@code POST /rest/api/3/search/jql}. */
    public record SearchRequest(String jql, List<String> fields, Integer maxResults, String nextPageToken) {
    }

    public record SearchResponse(List<JiraIssue> issues, String nextPageToken, Boolean isLast) {
    }

    /** {@code POST /rest/api/3/search/approximate-count}. */
    public record CountRequest(String jql) {
    }

    public record CountResponse(Long count) {
    }

    public record KeyReference(String key) {
    }

    public record NameReference(String name) {
    }

    public record AccountReference(String accountId) {
    }

    /** A project by key or, when no key is given, by id. */
    public record ProjectReference(String id, String key) {
    }

    /** The fields of {@code POST /rest/api/3/issue}; absent ones are left out (the mapper drops nulls). */
    public record IssueCreateFields(ProjectReference project,
                                    NameReference issuetype,
                                    String summary,
                                    Description description,
                                    AccountReference assignee,
                                    List<String> labels,
                                    NameReference priority,
                                    KeyReference parent) {
    }

    public record IssueCreateRequest(IssueCreateFields fields) {
    }

    public record CreatedIssue(String id, String key, String self) {
    }

    /** The fields of {@code PUT /rest/api/3/issue/{key}}; absent ones are left unchanged. */
    public record IssueUpdateFields(String summary, Description description, List<String> labels, NameReference priority) {
    }

    public record IssueUpdateRequest(IssueUpdateFields fields) {
    }

    /** {@code PUT /rest/api/3/issue/{key}/assignee}; a null account id unassigns. */
    public record AssigneeRequest(String accountId) {
    }

    /** {@code POST /rest/api/3/issue/{key}/comment}. */
    public record CommentRequest(Description body) {
    }

    public record CommentResponse(String id) {
    }

    /** {@code POST /rest/api/3/issueLink}. */
    public record IssueLinkRequest(NameReference type, KeyReference inwardIssue, KeyReference outwardIssue) {
    }

    /**
     * {@code GET /rest/api/3/issue/createmeta/{project}/issuetypes}. Jira has named the list both {@code issueTypes}
     * and {@code values}; either is read.
     */
    public record CreateMetaIssueTypes(List<CreateMetaIssueType> issueTypes, List<CreateMetaIssueType> values) {
        public List<CreateMetaIssueType> all() {
            return issueTypes != null ? issueTypes : values != null ? values : List.of();
        }
    }

    public record CreateMetaIssueType(String id, String name, Boolean subtask) {
    }

    /**
     * {@code GET /rest/api/3/issue/createmeta/{project}/issuetypes/{id}}. Named {@code fields}, {@code results} or
     * {@code values} depending on the Jira version; whichever is present is read.
     */
    public record CreateMetaFields(List<CreateMetaField> fields, List<CreateMetaField> results, List<CreateMetaField> values) {
        public List<CreateMetaField> all() {
            if (fields != null) {
                return fields;
            }

            return results != null ? results : values != null ? values : List.of();
        }
    }

    public record CreateMetaField(String fieldId, String key, String name, Boolean required, List<AllowedValue> allowedValues) {
    }

    public record AllowedValue(String id, String name, String value) {
    }

    /** {@code GET /rest/agile/1.0/board/{id}/sprint}. */
    public record Sprints(List<Sprint> values, Boolean isLast) {
    }

    public record Sprint(Long id, String name, String state, String startDate, String endDate, String goal) {
    }

    /** {@code POST /rest/agile/1.0/sprint/{id}/issue} and {@code POST /rest/agile/1.0/backlog/issue}. */
    public record IssueKeysRequest(List<String> issues) {
    }

    /** {@code POST /rest/agile/1.0/sprint/{id}}: a partial update. */
    public record SprintUpdateRequest(String state, String startDate, String endDate) {
    }
}
