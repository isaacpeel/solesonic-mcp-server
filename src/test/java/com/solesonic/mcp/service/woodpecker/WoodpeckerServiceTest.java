package com.solesonic.mcp.service.woodpecker;

import com.solesonic.mcp.exception.woodpecker.WoodpeckerFailureException;
import com.solesonic.model.woodpecker.WoodpeckerToolResults.AgentState;
import com.solesonic.model.woodpecker.WoodpeckerToolResults.RunProgress;
import com.solesonic.model.woodpecker.WoodpeckerToolResults.Stage;
import com.solesonic.model.woodpecker.WoodpeckerToolResults.RunStatus;
import com.solesonic.model.woodpecker.WoodpeckerToolResults.StartResult;
import com.solesonic.model.woodpecker.WoodpeckerToolResults.StatusResult;
import com.solesonic.model.woodpecker.WoodpeckerToolResults.NextDeploy;
import com.solesonic.service.woodpecker.DeploySequence;
import com.solesonic.service.woodpecker.DeploySequence.Deploy;
import com.solesonic.service.woodpecker.DeploySequenceStore;
import com.solesonic.service.woodpecker.WoodpeckerClient;
import com.solesonic.service.woodpecker.WoodpeckerPipelineCatalog.Selection;
import com.solesonic.service.woodpecker.WoodpeckerService;
import com.solesonic.service.woodpecker.WoodpeckerService.Decision;
import com.solesonic.service.woodpecker.WoodpeckerService.DeployRequest;
import com.solesonic.service.woodpecker.WoodpeckerService.Outcome;
import com.solesonic.service.woodpecker.WoodpeckerService.StartAttempt;
import com.solesonic.service.woodpecker.WoodpeckerStartClaims;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.web.reactive.function.client.ClientResponse;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.net.ConnectException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

import static com.solesonic.mcp.service.woodpecker.FakeWoodpecker.AGENT_RUNS;
import static com.solesonic.mcp.service.woodpecker.FakeWoodpecker.API_RUNS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WoodpeckerServiceTest {

    private static final ZoneId ZONE = ZoneId.of("America/New_York");
    private static final UUID USER = UUID.randomUUID();
    private static final DeployRequest API = new DeployRequest("solesonic-llm-api", null, null);
    private static final String START_API = "POST /api/repos/7/pipelines";
    private static final String START_AGENTS = "POST /api/repos/1/pipelines";
    private static final String NOT_CONFIRMED =
            "Woodpecker didn't confirm this. It may have started, so check its status before trying again.";

    private final FakeWoodpecker woodpecker = new FakeWoodpecker();
    private final WoodpeckerStartClaims claims = mock(WoodpeckerStartClaims.class);
    private final DeploySequenceStore sequences = mock(DeploySequenceStore.class);
    private final List<Selection> cards = new ArrayList<>();
    private final Function<List<Selection>, Decision> approve = answering(Decision.APPROVED);

    @BeforeEach
    void claimIsFree() {
        when(claims.claim(anyLong())).thenReturn(true);
    }

    private Function<List<Selection>, Decision> answering(Decision decision) {
        return selections -> {
            cards.addAll(selections);
            return decision;
        };
    }

    private WoodpeckerService service(Duration limit) {
        WoodpeckerClient client = woodpecker.client(limit);
        return new WoodpeckerService(client, woodpecker.catalog(client, Clock.systemUTC()), claims, sequences, FakeWoodpecker.URL);
    }

    private StartAttempt start(String pipeline, String... agents) {
        return service(Duration.ofSeconds(5)).start(List.of(new DeployRequest(pipeline, List.of(agents), null)), USER, ZONE, approve);
    }

    private String startFailure(String pipeline, String... agents) {
        String message = assertThrows(WoodpeckerFailureException.class, () -> start(pipeline, agents)).getMessage();
        assertFalse(message.contains(FakeWoodpecker.TOKEN));
        return message;
    }

    private StatusResult status(String pipeline, String... agents) {
        return service(Duration.ofSeconds(5)).status(pipeline, List.of(agents), ZONE);
    }

    /** 1798632000 is 2026-12-30T12:00:00Z. */
    private static String run(int number, String state, String more) {
        return "{\"number\":" + number + ",\"status\":\"" + state + "\",\"created\":1798632000,\"updated\":1798632060,"
                + "\"branch\":\"main\",\"commit\":\"abc123\"" + more + "}";
    }

    private static String agents(String names) {
        return ",\"variables\":{\"AGENTS\":\"" + names + "\"}";
    }

    private static String workflows(String... nameAndState) {
        List<String> workflows = new ArrayList<>();
        for (int index = 0; index < nameAndState.length; index += 2) {
            workflows.add("{\"name\":\"" + nameAndState[index] + "\",\"state\":\"" + nameAndState[index + 1] + "\"}");
        }
        return ",\"workflows\":[" + String.join(",", workflows) + "]";
    }

    private void agentRun(int number, String state, String more) {
        woodpecker.json("GET /api/repos/1/pipelines/" + number, run(number, state, more));
    }

    // --- starting ------------------------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {"solesonic-llm-api", "7"})
    void aStartSendsTheLiveBranchOnce_andSaysWhatStarted(String pipeline) {
        woodpecker.json(START_API, run(12, "pending", ""));

        StartAttempt attempt = start(pipeline);

        StartResult result = attempt.result();
        assertEquals(Outcome.STARTED, attempt.outcome());
        assertTrue(result.started());
        assertEquals(7, result.id());
        assertEquals("solesonic-llm-api", result.name());
        assertEquals(12, result.run());
        assertEquals("pending", result.state());
        assertEquals("2026-12-30T07:00:00-05:00", result.createdAt());
        assertEquals("abc123", result.commit());
        assertEquals("https://ci.test/repos/7/pipeline/12", result.url());
        assertNull(result.agents());
        assertTrue(result.message().contains("has started") && result.message().contains("not finished"));
        assertEquals("{\"branch\":\"2.1.0\",\"message\":\"solesonic-llm-api (from izzy-bot chat)\"}",
                woodpecker.bodies.get(START_API));
        assertEquals(1, woodpecker.starts());
        verify(claims).release(7);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "nba-agent        |           | nba-agent",
            "solesonic-agents | nba,log  | log-agent,nba-agent",
            "solesonic-agents | all      | log-agent,nba-agent,tv-agent"})
    void aStartOfAgentsAlwaysNamesThem(String pipeline, String asked, String sent) {
        woodpecker.json(START_AGENTS, run(80, "pending", ""));

        StartAttempt attempt = start(pipeline, asked == null ? new String[0] : asked.split(","));

        assertEquals(List.of(sent.split(",")), attempt.result().agents());
        assertEquals(List.of(sent.split(",")), cards.getFirst().agents());
        String body = woodpecker.bodies.get(START_AGENTS);
        assertTrue(body.contains("\"variables\":{\"AGENTS\":\"" + sent + "\"}"), body);
        assertTrue(body.contains(sent.replace(",", ", ") + " (from izzy-bot chat)"), body);
        assertFalse(body.contains("workflow"), body);
    }

    private StartAttempt startBoth(Decision decision) {
        return service(Duration.ofSeconds(5)).start(List.of(API, new DeployRequest("nba", null, null)), USER, ZONE, answering(decision));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void ofSeveralDeploysOnlyTheFirstStarts_andTheRestFollowsItsRun(boolean alreadyRunning) {
        woodpecker.json(START_API, run(12, "pending", ""));
        if (alreadyRunning) {
            woodpecker.json(API_RUNS, "[" + run(12, "running", "") + "]");
        }

        StartAttempt attempt = startBoth(Decision.APPROVED);

        assertEquals(alreadyRunning ? Outcome.RUNNING : Outcome.STARTED, attempt.outcome());
        assertEquals(List.of("solesonic-llm-api", "nba-agent"), cards.stream().map(Selection::target).toList());
        assertEquals(alreadyRunning ? 0 : 1, woodpecker.starts());
        assertTrue(attempt.result().message().endsWith("this starts by itself: nba-agent."), attempt.result().message());
        ArgumentCaptor<DeploySequence> saved = ArgumentCaptor.captor();
        verify(sequences).save(saved.capture());
        assertEquals(USER, saved.getValue().userId());
        assertEquals(List.of(new Deploy(cards.getFirst(), 12L, null), new Deploy(cards.getLast(), null, null)), saved.getValue().deploys());
    }

    @Test
    void whenTheFirstOfSeveralIsntStartedNoneFollows() {
        startBoth(Decision.REJECTED);
        woodpecker.json(START_API, run(12, "error", ""));
        assertTrue(startBoth(Decision.APPROVED).result().message().endsWith("nba-agent wasn't started either."));

        verify(sequences, never()).save(any());
    }

    @Test
    void theOtherDeploysAreCheckedBeforeAnythingIsAsked() {
        assertThrows(WoodpeckerFailureException.class, () -> service(Duration.ofSeconds(5))
                .start(List.of(API, new DeployRequest("nope", null, null)), USER, ZONE, approve));

        assertTrue(cards.isEmpty());
        assertEquals(0, woodpecker.starts());
    }

    @Test
    void whenTheRestCantBeSavedTheUserIsTold() {
        woodpecker.json(START_API, run(12, "pending", ""));
        doThrow(new IllegalStateException("redis")).when(sequences).save(any());

        StartResult result = startBoth(Decision.APPROVED).result();

        assertTrue(result.started());
        assertTrue(result.message().contains("nba-agent couldn't be queued"), result.message());
    }

    @Test
    void theProgressOfARunNamesTheDeployAfterIt() {
        woodpecker.json(START_API, run(12, "pending", ""));
        startBoth(Decision.APPROVED);
        when(sequences.all()).thenReturn(List.of(new DeploySequence(UUID.randomUUID(), USER, "UTC", Instant.now(),
                List.of(new Deploy(cards.getFirst(), 12L, null), new Deploy(cards.getLast(), 80L, null)))));
        woodpecker.json("GET /api/repos/7/pipelines/12", run(12, "success", ""));
        woodpecker.json("GET /api/repos/1/pipelines/80", run(80, "running", ""));

        assertEquals(new NextDeploy(1, "nba-agent", 80L, null), service(Duration.ofSeconds(5)).progress(7, 12, ZONE).next());
        assertNull(service(Duration.ofSeconds(5)).progress(1, 80, ZONE).next());
    }

    @Test
    void withoutAValidSelectionNothingIsAskedOrStarted() {
        assertTrue(startFailure("solesonic-agents").startsWith("Which agents?"));
        assertTrue(startFailure("solesonic-agents", "nba", "nope").startsWith("There is no agent 'nope'."));
        assertTrue(startFailure("solesonic-llm-api", "nba").startsWith("Only solesonic-agents"));
        assertTrue(cards.isEmpty());
        assertEquals(0, woodpecker.starts());
    }

    @ParameterizedTest
    @EnumSource(value = Decision.class, names = "APPROVED", mode = EnumSource.Mode.EXCLUDE)
    void anythingButAnApprovalStartsNothing(Decision decision) {
        StartAttempt attempt = service(Duration.ofSeconds(5)).start(List.of(API), USER, ZONE, answering(decision));

        assertFalse(attempt.result().started());
        assertTrue(attempt.result().message().endsWith("othing was started."), attempt.result().message());
        assertEquals(1, cards.size());
        assertEquals(0, woodpecker.starts());
        verify(claims, never()).claim(anyLong());
    }

    @ParameterizedTest
    @ValueSource(strings = {"created", "pending", "running", "blocked"})
    void aRunInProgressIsReportedWithoutACard(String state) {
        woodpecker.json(API_RUNS, "[" + run(11, state, "") + "," + run(10, "success", "") + "]");

        StartAttempt attempt = start("solesonic-llm-api");

        assertEquals(Outcome.RUNNING, attempt.outcome());
        assertFalse(attempt.result().started());
        assertEquals(11, attempt.result().run());
        assertEquals(state, attempt.result().state());
        assertTrue(cards.isEmpty());
        assertEquals(0, woodpecker.starts());
    }

    @Test
    void anAgentsRunInProgressCountsOnlyForItsUnfinishedAgents() {
        woodpecker.json(AGENT_RUNS, "[" + run(80, "running", agents("nba-agent,log-agent")) + "]");
        agentRun(80, "running", agents("nba-agent,log-agent") + workflows("nba-agent", "success", "log-agent", "pending"));
        woodpecker.json(START_AGENTS, run(81, "pending", ""));

        StartResult running = start("solesonic-agents", "nba", "log").result();
        assertFalse(running.started());
        assertEquals(80, running.run());
        assertEquals(List.of("log-agent"), running.agents());

        assertTrue(start("nba-agent").result().started());
        assertTrue(start("tv-agent").result().started());
    }

    @Test
    void anAgentsRunWithoutWorkflowsYetIsJudgedByItsSelection() {
        woodpecker.json(AGENT_RUNS, "[" + run(80, "created", agents("nba-agent")) + "]");
        agentRun(80, "created", agents("nba-agent"));
        woodpecker.json(START_AGENTS, run(81, "pending", ""));

        assertFalse(start("nba-agent").result().started());
        assertTrue(start("tv-agent").result().started());
    }

    @Test
    void aRunThatStartsWhileTheCardIsOpenStopsTheStart() {
        StartAttempt attempt = service(Duration.ofSeconds(5)).start(List.of(API), USER, ZONE, _ -> {
            woodpecker.json(API_RUNS, "[" + run(11, "running", "") + "]");
            return Decision.APPROVED;
        });

        assertEquals(Outcome.RUNNING, attempt.outcome());
        assertEquals(0, woodpecker.starts());
        verify(claims).release(7);
    }

    @Test
    void aTakenClaimStopsTheStart_andIsNotReleased() {
        when(claims.claim(7)).thenReturn(false);

        StartAttempt attempt = start("solesonic-llm-api");

        assertEquals(Outcome.RUNNING, attempt.outcome());
        assertFalse(attempt.result().started());
        assertEquals(0, woodpecker.starts());
        verify(claims, never()).release(anyLong());
    }

    @Test
    void nothingMatchedOrABadWorkflowFileIsAFailure() {
        woodpecker.routes.put(START_API, () -> Mono.just(ClientResponse.create(org.springframework.http.HttpStatus.NO_CONTENT).build()));
        assertTrue(startFailure("solesonic-llm-api").contains("othing was deployed"));

        woodpecker.json(START_API, run(12, "error", ""));
        StartAttempt attempt = start("solesonic-llm-api");
        assertEquals(Outcome.FAILED, attempt.outcome());
        assertFalse(attempt.result().started());
        assertEquals(12, attempt.result().run());
        assertTrue(attempt.result().message().contains("Nothing was deployed"));
    }

    @ParameterizedTest
    @ValueSource(ints = {500, 502, 503})
    void aServerErrorOnAStartIsUnknown_keepsTheClaim_andIsNotRepeated(int status) {
        woodpecker.status(START_API, status, "secret-token");

        assertEquals(NOT_CONFIRMED, startFailure("solesonic-llm-api"));
        assertEquals(1, woodpecker.starts());
        verify(claims, never()).release(anyLong());
    }

    @Test
    void aLostConnectionOrATimeoutOnAStartIsUnknown() {
        woodpecker.fails(START_API, new IOException("reset"));
        assertEquals(NOT_CONFIRMED, startFailure("solesonic-llm-api"));
        assertEquals(1, woodpecker.starts());

        woodpecker.routes.put(START_API, Mono::never);
        assertEquals(NOT_CONFIRMED, assertThrows(WoodpeckerFailureException.class, () -> service(Duration.ofMillis(300))
                .start(List.of(API), USER, ZONE, approve)).getMessage());
        verify(claims, never()).release(anyLong());
    }

    @Test
    void aStartThatWasNeverSentSaysThatNothingWasStarted() {
        woodpecker.fails(START_API, new ConnectException("refused"));
        assertEquals("Woodpecker can't be reached right now. Nothing was started.", startFailure("solesonic-llm-api"));
        verify(claims).release(7);

        woodpecker.fails(API_RUNS, new ConnectException("refused"));
        assertEquals("Woodpecker can't be reached right now. Nothing was started.", startFailure("solesonic-llm-api"));
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403})
    void aRefusedTokenIsNamedAsSuch(int status) {
        String expected = "Woodpecker refused izzy-bot's access. Its token needs to be replaced.";
        woodpecker.status(START_API, status, "secret-token");
        assertEquals(expected, startFailure("solesonic-llm-api"));

        woodpecker.status(API_RUNS, status, "secret-token");
        assertEquals(expected, statusFailure());
    }

    // --- status --------------------------------------------------------------------------------------------

    private String statusFailure() {
        String message = assertThrows(WoodpeckerFailureException.class, () -> status("solesonic-llm-api")).getMessage();
        assertFalse(message.contains(FakeWoodpecker.TOKEN));
        return message;
    }

    @ParameterizedTest
    @ValueSource(strings = {"created", "pending", "running", "success", "failure", "killed", "canceled", "skipped",
            "error", "blocked", "declined"})
    void theStatusIsThatOfTheNewestRun(String state) {
        woodpecker.json(API_RUNS, "[" + run(12, state, "") + "," + run(11, "success", "") + "]");
        woodpecker.json("GET /api/repos/7/pipelines/12", run(12, state, workflows("solesonic-llm-api", state)));

        StatusResult result = status("7");

        assertEquals(7, result.id());
        assertEquals("solesonic-llm-api", result.name());
        assertEquals(List.of(new RunStatus(12, state, "2026-12-30T07:00:00-05:00", "2026-12-30T07:01:00-05:00", "main",
                "abc123", "https://ci.test/repos/7/pipeline/12", null)), result.runs());
    }

    @Test
    void theAgentsNewestRunShowsEachAgent() {
        woodpecker.json(AGENT_RUNS, "[" + run(80, "failure", agents("nba-agent,log-agent")) + "]");
        agentRun(80, "failure", workflows("nba-agent", "failure", "log-agent", "success"));

        List<AgentState> expected = List.of(new AgentState("nba-agent", "failure"), new AgentState("log-agent", "success"));
        assertEquals(expected, status("solesonic-agents").runs().getFirst().agents());
        assertEquals(expected, status("solesonic-agents", "all").runs().getFirst().agents());
    }

    @Test
    void namedAgentsAreFoundInTheirOwnLatestRuns() {
        woodpecker.json(AGENT_RUNS, "[" + run(83, "success", agents("tv-agent")) + ","
                + run(82, "running", agents("nba-agent")) + ","
                + run(81, "success", ",\"selected_workflow\":\"log-agent\"") + ","
                + run(80, "success", "") + "]");
        agentRun(82, "running", workflows("nba-agent", "running"));
        agentRun(81, "success", workflows("log-agent", "success"));

        StatusResult result = status("solesonic-agents", "nba", "log");

        assertEquals(List.of(82L, 81L), result.runs().stream().map(RunStatus::run).toList());
        assertEquals(List.of(new AgentState("nba-agent", "running")), result.runs().getFirst().agents());
        assertEquals(List.of(new AgentState("log-agent", "success")), result.runs().getLast().agents());
        assertEquals(0, woodpecker.count("GET /api/repos/1/pipelines/83"));
        assertEquals(0, woodpecker.count("GET /api/repos/1/pipelines/80"));
    }

    @Test
    void anAgentOrPipelineWithoutARecentRunIsReportedAsSuch() {
        assertEquals("solesonic-llm-api has no recent run.", status("solesonic-llm-api").message());

        StatusResult result = status("tv-agent");
        assertTrue(result.runs().isEmpty());
        assertEquals("No recent run of tv-agent.", result.message());
    }

    // --- progress ------------------------------------------------------------------------------------------

    private static String workflow(String name, String state, String... stepAndState) {
        List<String> steps = new ArrayList<>();
        for (int index = 0; index < stepAndState.length; index += 2) {
            steps.add("{\"name\":\"" + stepAndState[index] + "\",\"state\":\"" + stepAndState[index + 1] + "\"}");
        }
        return "{\"name\":\"" + name + "\",\"state\":\"" + state + "\",\"children\":[" + String.join(",", steps) + "]}";
    }

    private RunProgress progress(String state, String... workflows) {
        agentRun(80, state, ",\"finished\":1798632120,\"workflows\":[" + String.join(",", workflows) + "]");
        return service(Duration.ofSeconds(5)).progress(1, 80, ZONE);
    }

    @Test
    void theProgressCountsFinishedSteps_andNamesTheOneRunning() {
        RunProgress progress = progress("running",
                workflow("nba-agent", "success", "git", "success", "deploy", "success"),
                workflow("log-agent", "running", "git", "success", "test", "running"));

        assertEquals(1, progress.id());
        assertEquals("solesonic-agents", progress.name());
        assertEquals(80, progress.run());
        assertEquals(75, progress.progress());
        assertEquals("Testing log-agent", progress.activity());
        assertEquals(List.of(new AgentState("nba-agent", "success"), new AgentState("log-agent", "running")), progress.agents());
        assertEquals("2026-12-30T07:02:00-05:00", progress.finishedAt());
        assertEquals("https://ci.test/repos/1/pipeline/80", progress.url());
    }

    @Test
    void theStagesAreTheStepsOfAllWorkflowsByName() {
        RunProgress progress = progress("running",
                """
                {"name":"nba-agent","state":"running","children":[
                 {"name":"git","state":"success","started":1798632000,"finished":1798632005},
                 {"name":"build","state":"success","started":1798632005,"finished":1798632065},
                 {"name":"test","state":"pending"}]}""",
                """
                {"name":"log-agent","state":"pending","children":[
                 {"name":"git","state":"success","started":1798632002,"finished":1798632010},
                 {"name":"build","state":"pending"},
                 {"name":"test","state":"pending"}]}""");

        assertEquals(List.of(
                new Stage("git", "success", 2, 2, "2026-12-30T07:00:00-05:00", "2026-12-30T07:00:10-05:00"),
                new Stage("build", "running", 1, 2, "2026-12-30T07:00:05-05:00", null),
                new Stage("test", "pending", 0, 2, null, null)), progress.stages());
    }

    @Test
    void aStageFailsWithAnyOfItsSteps_andIsSkippedOnlyWhenAllAre() {
        List<Stage> stages = progress("failure",
                workflow("nba-agent", "failure", "build", "success", "test", "failure", "deploy", "skipped"),
                workflow("log-agent", "running", "build", "skipped", "test", "running", "deploy", "skipped")).stages();

        assertEquals(List.of("success", "failure", "skipped"), stages.stream().map(Stage::state).toList());
        assertNull(progress("created").stages());
    }

    @Test
    void theProgressOfASingleWorkflowLeavesItsNameOut() {
        assertEquals("Building", progress("running",
                workflow("nba-agent", "running", "git", "success", "build", "running", "test", "pending")).activity());
        assertEquals("Testing", progress("running",
                workflow("nba-agent", "running", "git", "success", "build", "success", "test", "pending")).activity());
    }

    @Test
    void aRunThatHasntBegunIsWaiting() {
        assertEquals("Waiting to start", progress("pending", workflow("nba-agent", "pending", "git", "pending")).activity());
        assertEquals("Waiting for approval in Woodpecker", progress("blocked").activity());

        RunProgress created = progress("created");
        assertEquals("Waiting to start", created.activity());
        assertEquals(0, created.progress());
    }

    @Test
    void anEndedRunIsCompleteOnlyWhenItSucceeded_andAFailedOneNamesItsStep() {
        RunProgress succeeded = progress("success", workflow("nba-agent", "success", "git", "success", "deploy", "skipped"));
        assertEquals(100, succeeded.progress());
        assertNull(succeeded.activity());

        RunProgress failed = progress("failure",
                workflow("nba-agent", "failure", "git", "success", "test", "failure", "deploy", "skipped"));
        assertEquals("Testing", failed.activity());

        assertEquals(99, progress("running", workflow("nba-agent", "running", "git", "success")).progress());
    }

    @Test
    void theProgressOfAPipelineWithoutAgentsListsNone_andAnUnknownRepositoryIsNotRead() {
        woodpecker.json("GET /api/repos/7/pipelines/12", run(12, "running", workflows("solesonic-llm-api", "running")));
        assertNull(service(Duration.ofSeconds(5)).progress(7, 12, ZONE).agents());

        assertThrows(WoodpeckerFailureException.class, () -> service(Duration.ofSeconds(5)).progress(55, 12, ZONE));
        assertEquals(0, woodpecker.count("GET /api/repos/55/pipelines/12"));
    }

    @Test
    void failedReadsSayWhichFailureItWas_andOnlyALostConnectionIsRetriedOnce() {
        woodpecker.status(API_RUNS, 500, "secret-token");
        assertEquals("Woodpecker answered with an error (500). Try again later.", statusFailure());
        assertEquals(1, woodpecker.count(API_RUNS));

        woodpecker.fails(API_RUNS, new ConnectException("refused"));
        assertEquals("Woodpecker can't be reached right now.", statusFailure());
        assertEquals(3, woodpecker.count(API_RUNS));

        woodpecker.routes.put(API_RUNS, Mono::never);
        assertEquals("Woodpecker can't be reached right now.", assertThrows(WoodpeckerFailureException.class,
                () -> service(Duration.ofMillis(300)).status("solesonic-llm-api", null, ZONE)).getMessage());
    }
}
