package com.solesonic.mcp.tool.woodpecker;

import com.solesonic.service.woodpecker.WoodpeckerPipelineCatalog.Pipeline;
import com.solesonic.service.woodpecker.WoodpeckerPipelineCatalog.Selection;
import com.solesonic.service.woodpecker.WoodpeckerService.Decision;
import io.modelcontextprotocol.spec.McpSchema.ElicitRequest;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.annotation.context.McpSyncRequestContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import reactor.core.Exceptions;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

/**
 * Asks the user to approve a deploy, by MCP elicitation. The interrupt in {@code _meta} has the format of the GitHub
 * agent's cards (solesonic-agents, {@code github_agent/cards.py}), which the UI shows as the approval card.
 */
@Component
public class DeployApproval {
    private static final Logger log = LoggerFactory.getLogger(DeployApproval.class);

    /** Shorter than the 10 minutes llm-api gives the whole tool call, so that the start and its answer still fit. */
    static final Duration OPEN = Duration.ofMinutes(8);

    private static final String CHAT_ID = "chatId";
    private static final String DECISION = "decision";
    private static final String CARD_ID = "interruptId";
    private static final String APPROVE = "approve";

    private final JsonMapper jsonMapper;
    private final Duration open;

    @Autowired
    public DeployApproval(JsonMapper jsonMapper) {
        this(jsonMapper, OPEN);
    }

    DeployApproval(JsonMapper jsonMapper, Duration open) {
        this.jsonMapper = jsonMapper;
        this.open = open;
    }

    /** Asks once for all of the deploys, in their order. Waits for the answer, for at most {@link #OPEN}. Only an approval of this very card is one. */
    public Decision ask(McpSyncRequestContext context, List<Selection> selections) {
        if (!context.elicitEnabled()) {
            return Decision.UNAVAILABLE;
        }

        String cardId = "int_" + UUID.randomUUID().toString().replace("-", "");
        ElicitRequest card = card(cardId, selections, context.requestMeta());

        try {
            return Mono.fromCallable(() -> context.elicit(card))
                    .subscribeOn(Schedulers.boundedElastic())
                    .timeout(open)
                    .map(answer -> approves(answer, cardId) ? Decision.APPROVED : Decision.REJECTED)
                    .blockOptional()
                    .orElse(Decision.REJECTED);
        } catch (RuntimeException failure) {
            if (Exceptions.unwrap(failure) instanceof TimeoutException) {
                return Decision.EXPIRED;
            }

            log.warn("Could not ask for the approval of a deploy", failure);
            return Decision.UNAVAILABLE;
        }
    }

    private static boolean approves(ElicitResult answer, String cardId) {
        return answer.action() == ElicitResult.Action.ACCEPT
                && answer.content() != null
                && APPROVE.equals(answer.content().get(DECISION))
                && cardId.equals(answer.content().get(CARD_ID));
    }

    private ElicitRequest card(String cardId, List<Selection> selections, Map<String, Object> requestMeta) {
        Selection selection = selections.getFirst();
        Pipeline pipeline = selection.pipeline();
        List<String> agents = selection.agents();
        String subject = selections.stream().map(DeployApproval::subject).collect(Collectors.joining(", then "));
        String message = "Deploy " + subject + " to production?";

        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("pipeline", pipeline.name());
        fields.put("branch", pipeline.branch());
        if (!agents.isEmpty()) {
            fields.put("agents", agents);
        }
        if (selections.size() > 1) {
            fields.put("then", selections.stream().skip(1)
                    .map(next -> next.target() + " (" + next.pipeline().branch() + ")")
                    .toList());
        }

        Map<String, Object> proposal = new LinkedHashMap<>();
        proposal.put("type", "woodpecker.pipeline.start");
        proposal.put("fields", fields);

        Map<String, Object> interrupt = new LinkedHashMap<>();
        interrupt.put("id", cardId);
        interrupt.put("kind", "approval");
        interrupt.put("message", message);
        interrupt.put("severity", "normal");
        interrupt.put("proposal", proposal);
        interrupt.put("proposalHash", "sha256:" + sha256(jsonMapper.writeValueAsString(proposal)));
        interrupt.put("editable", List.of());
        interrupt.put("expiresAt", Instant.now().plus(open).truncatedTo(ChronoUnit.SECONDS).toString());
        interrupt.put("origin", List.of("woodpecker"));

        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("solesonic/interrupt", interrupt);
        if (requestMeta != null && requestMeta.get(CHAT_ID) != null) {
            meta.put(CHAT_ID, requestMeta.get(CHAT_ID));
        }

        return ElicitRequest.builder(message, schema(cardId, subject)).meta(meta).build();
    }

    private static String subject(Selection selection) {
        List<String> agents = selection.agents();
        return agents.size() > 1 ? agents.size() + " agents" : selection.target();
    }

    private static Map<String, Object> schema(String cardId, String subject) {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        DECISION, Map.of("type", "string", "title", "Decision", "oneOf", List.of(
                                Map.of("const", APPROVE, "title", "Approve"),
                                Map.of("const", "reject", "title", "Reject"))),
                        CARD_ID, Map.of("type", "string", "title", "For", "default", cardId, "oneOf", List.of(
                                Map.of("const", cardId, "title", subject)))),
                "required", List.of(DECISION, CARD_ID));
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException everyJvmHasIt) {
            throw new IllegalStateException(everyJvmHasIt);
        }
    }
}
