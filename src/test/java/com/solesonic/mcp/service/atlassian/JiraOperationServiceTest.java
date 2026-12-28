package com.solesonic.mcp.service.atlassian;

import com.solesonic.mcp.exception.McpToolFailureException;
import com.solesonic.mcp.security.identity.CallerIdentity;
import com.solesonic.model.atlassian.jira.operation.JiraToolResults.*;
import com.solesonic.service.atlassian.JiraAgileService;
import com.solesonic.service.atlassian.JiraIssueService;
import com.solesonic.service.atlassian.JiraOperationService;
import com.solesonic.service.atlassian.JiraUserService;
import com.solesonic.testsupport.RecordingExchangeFunction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.solesonic.testsupport.RecordingExchangeFunction.callerIdentityOf;
import static org.junit.jupiter.api.Assertions.*;

class JiraOperationServiceTest {

    private static final CallerIdentity CALLER = new CallerIdentity(UUID.fromString("7d0f7a0e-4a8f-4b83-9a55-0f2f7c3c2b11"));

    private RecordingExchangeFunction backend;
    private JiraOperationService service;

    @BeforeEach
    void setUp() {
        backend = new RecordingExchangeFunction();
        JiraIssueService issues = new JiraIssueService(backend.webClient());
        JiraAgileService agile = new JiraAgileService(backend.webClient());
        JiraUserService users = new JiraUserService(backend.webClient());
        for (Object target : List.of(issues, agile, users)) {
            ReflectionTestUtils.setField(target, "cloudIdPath", "cloud-id");
        }
        ReflectionTestUtils.setField(users, "pageSize", 100);
        service = new JiraOperationService(backend.webClient(), issues, agile, users);
        ReflectionTestUtils.setField(service, "cloudIdPath", "cloud-id");
        ReflectionTestUtils.setField(service, "jiraUrlTemplate", "https://jira.example/browse/{key}");
        ReflectionTestUtils.setField(service, "defaultProjectId", "10000");
    }

    @Test
    void search_lastPage_mapsCompactRecords_withoutACountCall() {
        backend.respondWithJson("""
                {"issues":[{"key":"PROJ-1","fields":{"summary":"Login times out","status":{"name":"To Do"},
                 "issuetype":{"name":"Bug"},"assignee":{"accountId":"acc-1","displayName":"Ana"},"labels":["auth"]}}],
                 "isLast":true}""");

        SearchResult result = service.search(CALLER, "project = PROJ", 10, null);

        assertEquals(1, backend.requests().size());
        assertEquals(HttpMethod.POST, backend.onlyRequest().method());
        assertTrue(backend.onlyRequest().url().getPath().endsWith("/rest/api/3/search/jql"));
        assertEquals(Optional.of(CALLER), callerIdentityOf(backend.onlyRequest()));
        assertTrue(result.isLast());
        assertEquals(1L, result.total());
        IssueSummary issue = result.issues().getFirst();
        assertEquals("PROJ-1", issue.key());
        assertEquals("Ana", issue.assignee());
        assertEquals("acc-1", issue.assigneeAccountId());
        assertEquals("https://jira.example/browse/PROJ-1", issue.url());
    }

    @Test
    void search_withMorePages_countsAndReturnsTheToken() {
        backend.respondWithJson("{\"issues\":[{\"key\":\"PROJ-1\",\"fields\":{}}],\"nextPageToken\":\"t2\",\"isLast\":false}");
        backend.respondWithJson("{\"count\":42}");

        SearchResult result = service.search(CALLER, "project = PROJ", 1, null);

        assertFalse(result.isLast());
        assertEquals("t2", result.nextPageToken());
        assertEquals(42L, result.total());
        assertTrue(backend.requests().get(1).url().getPath().endsWith("/search/approximate-count"));
    }

    @Test
    void search_withoutJql_isRefusedBeforeAnyCall() {
        assertThrows(McpToolFailureException.class, () -> service.search(CALLER, " ", null, null));
        assertTrue(backend.requests().isEmpty());
    }

    @Test
    void createIssue_postsToTheIssueEndpoint_andReturnsTheKeyAndLink() {
        backend.respondWithJson("{\"id\":\"1\",\"key\":\"PROJ-57\"}");

        WriteResult result = service.createIssue(CALLER, null, null, "Session timeout warning", "As a user...",
                "acc-1", List.of("auth"), null, null);

        assertEquals(HttpMethod.POST, backend.onlyRequest().method());
        assertTrue(backend.onlyRequest().url().getPath().endsWith("/rest/api/3/issue"));
        assertEquals(List.of("PROJ-57"), result.issueKeys());
        assertEquals(List.of("https://jira.example/browse/PROJ-57"), result.urls());
        assertFalse(result.replayed());
    }

    @Test
    void createIssue_withoutASummary_isRefused() {
        assertThrows(McpToolFailureException.class,
                () -> service.createIssue(CALLER, null, null, "", null, null, null, null, null));
        assertTrue(backend.requests().isEmpty());
    }

    @Test
    void transitionIssues_resolvesTheTransitionByTargetStatusName() {
        backend.respondWithJson("{\"transitions\":[{\"id\":\"31\",\"name\":\"Finish\",\"to\":{\"name\":\"Done\"}}]}");
        backend.respondWithStatus(org.springframework.http.HttpStatus.NO_CONTENT);

        WriteResult result = service.transitionIssues(CALLER, List.of("proj-42"), "done");

        assertEquals(List.of("PROJ-42"), result.issueKeys());
        assertEquals(HttpMethod.POST, backend.requests().get(1).method());
        assertTrue(backend.requests().get(1).url().getPath().endsWith("/issue/PROJ-42/transitions"));
    }

    @Test
    void transitionIssues_whenNoIssueCanMove_failsWithTheAvailableTransitions() {
        backend.respondWithJson("{\"transitions\":[{\"id\":\"11\",\"name\":\"Start\",\"to\":{\"name\":\"In Progress\"}}]}");

        McpToolFailureException failure = assertThrows(McpToolFailureException.class,
                () -> service.transitionIssues(CALLER, List.of("PROJ-42"), "Done"));

        assertTrue(failure.getMessage().contains("Start"));
    }

    @Test
    void bulkWrites_refuseMoreThanFiftyIssues() {
        List<String> keys = java.util.stream.IntStream.rangeClosed(1, 51).mapToObj(n -> "PROJ-" + n).toList();

        assertThrows(McpToolFailureException.class, () -> service.moveToBacklog(CALLER, keys));
        assertTrue(backend.requests().isEmpty());
    }

    @Test
    void issueKeys_mustLookLikeKeys() {
        assertThrows(McpToolFailureException.class, () -> service.deleteIssue(CALLER, "../../admin"));
        assertTrue(backend.requests().isEmpty());
    }

    @Test
    void moveToSprint_postsTheKeysToTheSprint() {
        WriteResult result = service.moveToSprint(CALLER, "14", List.of("PROJ-1", "PROJ-2"));

        assertTrue(backend.onlyRequest().url().getPath().endsWith("/rest/agile/1.0/sprint/14/issue"));
        assertEquals(List.of("PROJ-1", "PROJ-2"), result.issueKeys());
    }

    @Test
    void sprints_needANumericBoardId() {
        assertThrows(McpToolFailureException.class, () -> service.sprints(CALLER, "board one", null));
    }

    @Test
    void details_readsTheDescriptionAsText_andTheTransitions() {
        backend.respondWithJson("""
                {"key":"PROJ-9","fields":{"summary":"S","status":{"name":"To Do"},"project":{"key":"PROJ"},
                 "description":{"type":"doc","version":1,"content":[{"type":"paragraph","content":[{"type":"text","text":"Hello"}]}]}}}""");
        backend.respondWithJson("{\"transitions\":[{\"id\":\"31\",\"name\":\"Finish\",\"to\":{\"name\":\"Done\"}}]}");

        IssueDetails details = service.details(CALLER, "PROJ-9");

        assertEquals("Hello", details.description());
        assertEquals("PROJ", details.project());
        assertEquals("Done", details.transitions().getFirst().toStatus());
    }

    @Test
    void details_listsTheAttachments() {
        backend.respondWithJson("""
                {"key":"PROJ-9","fields":{"summary":"S","attachment":[{"id":"501","filename":"trace.log","size":2048,
                 "created":"2026-12-20T10:15:00.000+0000","mimeType":"text/plain","content":"https://x/501",
                 "author":{"accountId":"acc-1","displayName":"Ana"}}]}}""");

        IssueDetails details = service.details(CALLER, "PROJ-9");

        assertTrue(backend.requests().getFirst().url().getQuery().contains("attachment"));
        assertEquals(List.of(new AttachmentSummary("501", "trace.log", 2048L, "2026-12-20T10:15:00.000+0000", "Ana")),
                details.attachments());
    }

    @Test
    void details_withoutAttachments_hasAnEmptyList() {
        backend.respondWithJson("{\"key\":\"PROJ-9\",\"fields\":{\"summary\":\"S\"}}");

        assertEquals(List.of(), service.details(CALLER, "PROJ-9").attachments());
    }
}
