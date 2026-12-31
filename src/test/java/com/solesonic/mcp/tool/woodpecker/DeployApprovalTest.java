package com.solesonic.mcp.tool.woodpecker;

import com.solesonic.mcp.config.JacksonConfig;
import com.solesonic.service.woodpecker.WoodpeckerPipelineCatalog.Pipeline;
import com.solesonic.service.woodpecker.WoodpeckerPipelineCatalog.Selection;
import com.solesonic.service.woodpecker.WoodpeckerService.Decision;
import io.modelcontextprotocol.spec.McpSchema.ElicitFormRequest;
import io.modelcontextprotocol.spec.McpSchema.ElicitRequest;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult.Action;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.annotation.context.McpSyncRequestContext;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DeployApprovalTest {

    private static final Pipeline API = new Pipeline(7, "solesonic-llm-api", "2.1.0", List.of());
    private static final Pipeline AGENTS = new Pipeline(1, "solesonic-agents", "main", List.of("log-agent", "nba-agent"));

    private final McpSyncRequestContext context = mock(McpSyncRequestContext.class);
    private final AtomicReference<ElicitFormRequest> shown = new AtomicReference<>();
    private DeployApproval approval = new DeployApproval(new JacksonConfig().jsonMapper());

    @BeforeEach
    void aClientThatCanAsk() {
        when(context.elicitEnabled()).thenReturn(true);
        when(context.requestMeta()).thenReturn(Map.of("chatId", "chat-1", "other", "x"));
    }

    private Decision ask(Selection selection, Function<String, ElicitResult> answer) {
        return ask(answer, selection);
    }

    private Decision ask(Function<String, ElicitResult> answer, Selection... selections) {
        org.mockito.Mockito.doAnswer(call -> {
            shown.set(call.getArgument(0));
            return answer.apply((String) interrupt().get("id"));
        }).when(context).elicit(any(ElicitRequest.class));
        return approval.ask(context, List.of(selections));
    }

    private Decision askApi(Function<String, ElicitResult> answer) {
        return ask(new Selection(API, List.of()), answer);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> interrupt() {
        return (Map<String, Object>) shown.get().meta().get("solesonic/interrupt");
    }

    private static ElicitResult accept(String decision, String id) {
        return new ElicitResult(Action.ACCEPT, Map.of("decision", decision, "interruptId", id));
    }

    @Test
    void onlyAnApprovalOfThisCardApproves() {
        assertEquals(Decision.APPROVED, askApi(id -> accept("approve", id)));
        assertEquals(Decision.REJECTED, askApi(id -> accept("reject", id)));
        assertEquals(Decision.REJECTED, askApi(_ -> accept("approve", "int_other")));
        assertEquals(Decision.REJECTED, askApi(_ -> new ElicitResult(Action.ACCEPT, null)));
        assertEquals(Decision.REJECTED, askApi(id -> new ElicitResult(Action.DECLINE, Map.of("decision", "approve", "interruptId", id))));
        assertEquals(Decision.REJECTED, askApi(_ -> new ElicitResult(Action.CANCEL, null)));
        assertEquals(Decision.REJECTED, askApi(_ -> null));
    }

    @Test
    void withoutAnAnswerInTimeTheCardExpires() {
        approval = new DeployApproval(new JacksonConfig().jsonMapper(), Duration.ofMillis(200));

        assertEquals(Decision.EXPIRED, askApi(id -> {
            try {
                Thread.sleep(5_000);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
            return accept("approve", id);
        }));
    }

    @Test
    void aClientThatCantAskOrAFailedQuestionApprovesNothing() {
        assertEquals(Decision.UNAVAILABLE, askApi(_ -> {
            throw new IllegalStateException("lost");
        }));

        McpSyncRequestContext silent = mock(McpSyncRequestContext.class);
        assertEquals(Decision.UNAVAILABLE, approval.ask(silent, List.of(new Selection(API, List.of()))));
        verify(silent, never()).elicit(any(ElicitRequest.class));
    }

    @Test
    void theCardShowsWhatWillBeDeployed_inTheCallersChat() {
        ask(new Selection(AGENTS, List.of("log-agent", "nba-agent")), id -> accept("approve", id));

        assertEquals("Deploy 2 agents to production?", shown.get().message());
        assertEquals("chat-1", shown.get().meta().get("chatId"));
        assertFalse(shown.get().meta().containsKey("other"));
        assertEquals("approval", interrupt().get("kind"));
        assertEquals("normal", interrupt().get("severity"));
        assertEquals(Map.of("type", "woodpecker.pipeline.start", "fields", Map.of("pipeline", "solesonic-agents",
                "branch", "main", "agents", List.of("log-agent", "nba-agent"))), interrupt().get("proposal"));
        assertTrue(interrupt().get("proposalHash").toString().startsWith("sha256:"));
        assertEquals(List.of("decision", "interruptId"), shown.get().requestedSchema().get("required"));
    }

    @Test
    void theQuestionNamesTheOneThingDeployed() {
        askApi(id -> accept("reject", id));
        assertEquals("Deploy solesonic-llm-api to production?", shown.get().message());

        ask(new Selection(AGENTS, List.of("nba-agent")), id -> accept("reject", id));
        assertEquals("Deploy nba-agent to production?", shown.get().message());
    }

    @Test
    void oneCardAsksForSeveralDeploysInTheirOrder() {
        ask(id -> accept("approve", id), new Selection(API, List.of()), new Selection(AGENTS, List.of("log-agent", "nba-agent")));

        assertEquals("Deploy solesonic-llm-api, then 2 agents to production?", shown.get().message());
        assertEquals(Map.of("type", "woodpecker.pipeline.start", "fields", Map.of("pipeline", "solesonic-llm-api",
                "branch", "2.1.0", "then", List.of("log-agent, nba-agent (main)"))), interrupt().get("proposal"));
    }

    @Test
    void aClientThatSendsNoChatIsStillAsked() {
        when(context.requestMeta()).thenReturn(null);

        assertEquals(Decision.APPROVED, askApi(id -> accept("approve", id)));
        assertFalse(shown.get().meta().containsKey("chatId"));
    }
}
