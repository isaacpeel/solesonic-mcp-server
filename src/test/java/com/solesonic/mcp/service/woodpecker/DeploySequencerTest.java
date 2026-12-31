package com.solesonic.mcp.service.woodpecker;

import com.solesonic.mcp.config.JacksonConfig;
import com.solesonic.service.woodpecker.DeploySequence;
import com.solesonic.service.woodpecker.DeploySequence.Deploy;
import com.solesonic.service.woodpecker.DeploySequenceStore;
import com.solesonic.service.woodpecker.DeploySequencer;
import com.solesonic.service.woodpecker.WoodpeckerClient;
import com.solesonic.service.woodpecker.WoodpeckerPipelineCatalog.Pipeline;
import com.solesonic.service.woodpecker.WoodpeckerPipelineCatalog.Selection;
import com.solesonic.service.woodpecker.WoodpeckerService;
import com.solesonic.service.woodpecker.WoodpeckerStartClaims;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.redisson.api.RMap;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

import java.net.ConnectException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.solesonic.mcp.service.woodpecker.FakeWoodpecker.API_RUNS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DeploySequencerTest {

    private static final Instant NOW = Instant.parse("2026-12-31T12:00:00Z");
    private static final String FIRST = "GET /api/repos/9/pipelines/45";
    private static final String START_API = "POST /api/repos/7/pipelines";

    private final FakeWoodpecker woodpecker = new FakeWoodpecker();
    private final Map<String, String> redis = new LinkedHashMap<>();
    private DeploySequenceStore store;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void redisHoldsTheSequences() {
        RedissonClient redissonClient = mock(RedissonClient.class);
        RMap<Object, Object> map = mock(RMap.class);
        when(redissonClient.getMap("mcp:woodpecker:sequences", StringCodec.INSTANCE)).thenReturn(map);
        when(map.fastPut(any(), any())).thenAnswer(call -> redis.put(call.getArgument(0), call.getArgument(1)) == null);
        when(map.readAllValues()).thenAnswer(_ -> List.copyOf(redis.values()));
        when(map.fastRemove(any(Object[].class))).thenAnswer(call -> redis.remove(call.<String>getArgument(0)) == null ? 0L : 1L);
        store = new DeploySequenceStore(redissonClient, new JacksonConfig().jsonMapper());

        store.save(new DeploySequence(UUID.randomUUID(), UUID.randomUUID(), "America/New_York", NOW, List.of(
                new Deploy(new Selection(new Pipeline(9, "lexa-bot", "main", List.of()), List.of()), 45L, null),
                new Deploy(new Selection(new Pipeline(7, "solesonic-llm-api", "2.1.0", List.of()), List.of()), null, null),
                new Deploy(new Selection(new Pipeline(1, "solesonic-agents", "main", List.of("nba-agent")), List.of("nba-agent")), null, null))));
        woodpecker.json(START_API, run(12, "pending"));
    }

    private static String run(int number, String status) {
        return "{\"number\":" + number + ",\"status\":\"" + status + "\"}";
    }

    private void advance(Duration later) {
        WoodpeckerClient client = woodpecker.client(Duration.ofSeconds(5));
        WoodpeckerStartClaims claims = mock(WoodpeckerStartClaims.class);
        when(claims.claim(anyLong())).thenReturn(true);
        WoodpeckerService service = new WoodpeckerService(client, woodpecker.catalog(client, Clock.systemUTC()), claims, store, FakeWoodpecker.URL);
        new DeploySequencer(store, service, client, Clock.fixed(NOW.plus(later), ZoneOffset.UTC)).advance();
    }

    private Deploy deploy(int index) {
        return store.all().getFirst().deploys().get(index);
    }

    @ParameterizedTest
    @ValueSource(strings = {"created", "pending", "running", "blocked"})
    void whileARunGoesOnNothingStarts(String status) {
        woodpecker.json(FIRST, run(45, status));

        advance(Duration.ZERO);

        assertEquals(0, woodpecker.starts());
        assertNull(deploy(1).message());
    }

    @Test
    void eachStartsOnceTheOneBeforeItHasSucceeded() {
        woodpecker.json(FIRST, run(45, "success"));
        woodpecker.json("GET /api/repos/7/pipelines/12", run(12, "running"));

        advance(Duration.ZERO);
        advance(Duration.ZERO);

        assertEquals(1, woodpecker.starts());
        assertTrue(woodpecker.bodies.get(START_API).contains("\"branch\":\"2.1.0\""));
        assertEquals(12L, deploy(1).run());
        assertNull(deploy(2).run());

        woodpecker.json("GET /api/repos/7/pipelines/12", run(12, "success"));
        woodpecker.json("POST /api/repos/1/pipelines", run(80, "pending"));
        advance(Duration.ZERO);

        assertEquals(80L, deploy(2).run());
        assertTrue(woodpecker.bodies.get("POST /api/repos/1/pipelines").contains("\"AGENTS\":\"nba-agent\""));
    }

    @ParameterizedTest
    @ValueSource(strings = {"failure", "error", "killed", "canceled", "declined", "skipped"})
    void whenARunDoesntSucceedTheRestIsGivenUp(String status) {
        woodpecker.json(FIRST, run(45, status));

        advance(Duration.ZERO);
        woodpecker.json(FIRST, run(45, "success"));
        advance(Duration.ZERO);

        assertEquals("solesonic-llm-api wasn't started, because the deploy of lexa-bot didn't succeed.", deploy(1).message());
        assertEquals(0, woodpecker.starts());
    }

    @Test
    void aRunAlreadyStartedIsTakenOver_notStartedAgain() {
        woodpecker.json(FIRST, run(45, "success"));
        woodpecker.json(API_RUNS, "[" + run(11, "running") + "]");

        advance(Duration.ZERO);

        assertEquals(11L, deploy(1).run());
        assertEquals(0, woodpecker.starts());
    }

    @Test
    void whileWoodpeckerIsAwayItKeepsTrying_butAnUnconfirmedStartIsNeverSentAgain() {
        woodpecker.fails(FIRST, new ConnectException());
        advance(Duration.ZERO);
        woodpecker.json(FIRST, run(45, "success"));
        woodpecker.fails(START_API, new ConnectException());
        advance(Duration.ZERO);
        assertNull(deploy(1).message());

        woodpecker.status(START_API, 502, "");
        advance(Duration.ZERO);
        long sent = woodpecker.starts();
        advance(Duration.ZERO);

        assertEquals(sent, woodpecker.starts());
        assertTrue(deploy(1).message().contains("It may have started"), deploy(1).message());
    }

    @Test
    void anOldApprovalStartsNothing_andAFinishedSequenceIsForgottenInTheEnd() {
        woodpecker.json(FIRST, run(45, "success"));

        advance(Duration.ofHours(3));
        assertEquals(0, woodpecker.starts());
        assertTrue(deploy(1).message().contains("took too long"));

        advance(Duration.ofDays(8));
        assertTrue(redis.isEmpty());
    }
}
