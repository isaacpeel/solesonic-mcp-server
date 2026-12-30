package com.solesonic.mcp.service.woodpecker;

import com.solesonic.mcp.exception.woodpecker.WoodpeckerFailureException;
import com.solesonic.service.woodpecker.WoodpeckerPipelineCatalog;
import com.solesonic.service.woodpecker.WoodpeckerPipelineCatalog.Selection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.ConnectException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WoodpeckerPipelineCatalogTest {

    private Instant now = Instant.parse("2026-12-30T12:00:00Z");
    private final FakeWoodpecker woodpecker = new FakeWoodpecker();
    private final WoodpeckerPipelineCatalog catalog = woodpecker.catalog(woodpecker.client(Duration.ofSeconds(5)), new Clock() {
        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    });

    private String refusal(String pipeline, List<String> agents) {
        return assertThrows(WoodpeckerFailureException.class, () -> catalog.resolveForStart(pipeline, agents, null)).getMessage();
    }

    @ParameterizedTest
    @ValueSource(strings = {"solesonic-llm-api", "Solesonic LLM API", " solesonic-llm-api ", "7"})
    void aPipelineIsFoundByNameOrRepositoryId(String input) {
        Selection selection = catalog.resolveForStart(input, null, null);

        assertEquals(7, selection.pipeline().id());
        assertEquals("solesonic-llm-api", selection.pipeline().name());
        assertEquals("2.1.0", selection.pipeline().branch());
        assertEquals(List.of(), selection.agents());
    }

    @ParameterizedTest
    @ValueSource(strings = {"nba-agent", "NBA agent", "nba"})
    void anAgentsNameMeansTheAgentsRepositoryWithThatAgent(String input) {
        Selection selection = catalog.resolveForStart(input, List.of("log"), null);

        assertEquals(1, selection.pipeline().id());
        assertEquals(List.of("log-agent", "nba-agent"), selection.agents());
    }

    @Test
    void allNamesEveryAgent() {
        assertEquals(List.of("log-agent", "nba-agent", "tv-agent"),
                catalog.resolveForStart("solesonic-agents", List.of("All"), null).agents());
    }

    @Test
    void anUnknownNameOrIdListsTheValidOnes() {
        String expected = "The pipelines are: solesonic-agents, solesonic-llm-api, lexa-bot.";

        assertEquals("No deploy pipeline matches 'nope'. " + expected, refusal("nope", null));
        assertEquals("No deploy pipeline matches '12'. " + expected, refusal("12", null));
        assertEquals("No deploy pipeline matches '99999999999999999999'. " + expected, refusal("99999999999999999999", null));
        assertEquals("No deploy pipeline matches ''. " + expected, refusal(null, null));
    }

    @Test
    void aStartOfTheAgentsNeedsASelection() {
        String expected = "Which agents? Name one or more, or say all. The agents are: log-agent, nba-agent, tv-agent.";

        assertEquals(expected, refusal("solesonic-agents", null));
        assertEquals(expected, refusal("1", List.of(" ")));
        assertEquals(List.of(), catalog.resolve("solesonic-agents", null).agents());
    }

    @Test
    void oneUnknownAgentRefusesThemAll() {
        assertEquals("There is no agent 'nab'. Nothing was started. The agents are: log-agent, nba-agent, tv-agent.",
                refusal("solesonic-agents", List.of("log-agent", "nab")));
        assertEquals("There is no agent 'nab'. The agents are: log-agent, nba-agent, tv-agent.",
                assertThrows(WoodpeckerFailureException.class,
                        () -> catalog.resolve("solesonic-agents", List.of("nab"))).getMessage());
    }

    @Test
    void allStandsAlone_andOnlyTheAgentsRepositoryTakesAgents() {
        assertTrue(refusal("solesonic-agents", List.of("all", "nba-agent")).startsWith("Name the agents or say all, not both."));
        assertTrue(refusal("solesonic-llm-api", List.of("nba-agent")).startsWith("Only solesonic-agents takes agents."));
    }

    @Test
    void aRepositoryThatCantBeReadDoesntStopTheOthers_andIsNotReportedAsNotFound() {
        woodpecker.fails(FakeWoodpecker.LOOKUP + "lexa-bot", new ConnectException("refused"));

        assertEquals(7, catalog.resolveForStart("solesonic-llm-api", null, null).pipeline().id());
        assertEquals("Woodpecker can't be reached right now.", refusal("lexa-bot", null));
        assertTrue(refusal("nope", null).startsWith("izzy-bot couldn't check every deploy pipeline"));
    }

    @Test
    void theAnswerIsKeptForFiveMinutes_andReadAgainOnceWhenSomethingIsntFound() {
        String lookup = FakeWoodpecker.LOOKUP + "solesonic-llm-api";
        catalog.resolve("7", null);
        catalog.resolve("7", null);
        assertEquals(1, woodpecker.count(lookup));

        now = now.plus(Duration.ofMinutes(6));
        catalog.resolve("7", null);
        assertEquals(2, woodpecker.count(lookup));

        woodpecker.json(FakeWoodpecker.WORKFLOWS, "[{\"name\":\"new-agent\"}]");
        assertEquals(List.of("new-agent"), catalog.resolve("new-agent", null).agents());
        assertEquals(3, woodpecker.count(lookup));
    }

    private String branch(String pipeline, String named) {
        return catalog.resolveForStart(pipeline, null, named).pipeline().branch();
    }

    @Test
    void withoutABranchTheHighestVersionIsDeployed_andWithoutVersionsTheDefaultBranch() {
        assertEquals("2.1.0", branch("solesonic-llm-api", null));
        assertEquals("main", branch("lexa-bot", " "));

        woodpecker.branches(7, "main", "2.9.0", "v2.10.0", "2.10", "feature/3.0.0", "3", "20261230");
        assertEquals("v2.10.0", branch("solesonic-llm-api", null));
    }

    @Test
    void aNewVersionIsDeployedAsSoonAsItIsPushed() {
        assertEquals("2.1.0", branch("solesonic-llm-api", null));
        woodpecker.branches(7, "main", "2.1.0", "2.1.1");
        assertEquals("2.1.1", branch("solesonic-llm-api", null));
    }

    @Test
    void aNamedBranchIsDeployed_andOneThatIsntThereRefused() {
        assertEquals("2.0.0", branch("solesonic-llm-api", " 2.0.0 "));
        assertEquals("main", branch("solesonic-llm-api", "Main"));
        assertEquals("solesonic-llm-api has no branch '2.2.0'. Nothing was started. Its branches are: main, 2.0.0, 2.1.0, 2.1.0-draft.",
                assertThrows(WoodpeckerFailureException.class, () -> branch("solesonic-llm-api", "2.2.0")).getMessage());
    }

    @Test
    void everyPageOfBranchesIsRead() {
        woodpecker.branches(7, java.util.stream.IntStream.range(0, 50).mapToObj(number -> "1." + number).toArray(String[]::new));
        woodpecker.json("GET /api/repos/7/branches?page=2&perPage=50", "[\"2.1.1\"]");
        assertEquals("2.1.1", branch("solesonic-llm-api", null));
    }

    @Test
    void whenTheBranchesCantBeReadNothingIsGuessed() {
        woodpecker.fails(FakeWoodpecker.branchesOf(7), new ConnectException("refused"));
        assertThrows(WoodpeckerFailureException.class, () -> branch("solesonic-llm-api", null));
    }
}
