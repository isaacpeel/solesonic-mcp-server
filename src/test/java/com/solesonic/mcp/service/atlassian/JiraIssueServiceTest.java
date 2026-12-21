package com.solesonic.mcp.service.atlassian;

import com.solesonic.mcp.security.identity.CallerIdentity;
import com.solesonic.model.atlassian.jira.JiraIssue;
import com.solesonic.model.atlassian.jira.Transitions;
import com.solesonic.service.atlassian.JiraIssueService;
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

class JiraIssueServiceTest {

    private static final CallerIdentity CALLER = new CallerIdentity(UUID.fromString("7d0f7a0e-4a8f-4b83-9a55-0f2f7c3c2b11"));

    private RecordingExchangeFunction backend;
    private JiraIssueService service;

    @BeforeEach
    void setUp() {
        backend = new RecordingExchangeFunction();
        service = new JiraIssueService(backend.webClient());
        ReflectionTestUtils.setField(service, "cloudIdPath", "cloud-id");
    }

    @Test
    void get_shouldReturnIssue_andCarryTheCaller() {
        backend.respondWithJson("{\"id\":\"123\",\"key\":\"ISSUE-1\"}");

        JiraIssue result = service.get(CALLER, "ISSUE-1");

        assertEquals("123", result.id());
        assertEquals("ISSUE-1", result.key());
        assertEquals(Optional.of(CALLER), callerIdentityOf(backend.onlyRequest()));
        assertTrue(backend.onlyRequest().url().getPath().endsWith("/issue/ISSUE-1"));
    }

    @Test
    void delete_carriesTheCaller() {
        service.delete(CALLER, "ISSUE-3");

        assertEquals(HttpMethod.DELETE, backend.onlyRequest().method());
        assertEquals(Optional.of(CALLER), callerIdentityOf(backend.onlyRequest()));
    }

    @Test
    void getTransitions_carriesTheCaller() {
        backend.respondWithJson("{\"transitions\":[{\"id\":\"31\",\"name\":\"Done\"}]}");

        Transitions transitions = service.getTransitions(CALLER, "ISSUE-4");

        assertEquals("31", transitions.transitions().getFirst().id());
        assertEquals(Optional.of(CALLER), callerIdentityOf(backend.onlyRequest()));
    }

    @Test
    void transitionIssue_carriesTheCaller() {
        service.transitionIssue(CALLER, "ISSUE-5", "31");

        assertEquals(HttpMethod.POST, backend.onlyRequest().method());
        assertEquals(Optional.of(CALLER), callerIdentityOf(backend.onlyRequest()));
    }

}
