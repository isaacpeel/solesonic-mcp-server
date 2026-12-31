package com.solesonic.service.woodpecker;

import com.solesonic.mcp.exception.woodpecker.WoodpeckerFailureException;
import com.solesonic.mcp.exception.woodpecker.WoodpeckerFailureException.Kind;
import com.solesonic.model.woodpecker.WoodpeckerApi.Run;
import com.solesonic.model.woodpecker.WoodpeckerApi.StartOptions;
import com.solesonic.model.woodpecker.WoodpeckerApi.Step;
import com.solesonic.model.woodpecker.WoodpeckerApi.Workflow;
import com.solesonic.model.woodpecker.WoodpeckerToolResults.AgentState;
import com.solesonic.model.woodpecker.WoodpeckerToolResults.NextDeploy;
import com.solesonic.model.woodpecker.WoodpeckerToolResults.RunProgress;
import com.solesonic.model.woodpecker.WoodpeckerToolResults.RunStatus;
import com.solesonic.model.woodpecker.WoodpeckerToolResults.Stage;
import com.solesonic.model.woodpecker.WoodpeckerToolResults.StartResult;
import com.solesonic.model.woodpecker.WoodpeckerToolResults.StatusResult;
import com.solesonic.service.woodpecker.DeploySequence.Deploy;
import com.solesonic.service.woodpecker.WoodpeckerPipelineCatalog.Pipeline;
import com.solesonic.service.woodpecker.WoodpeckerPipelineCatalog.Selection;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Starts deploys, each after the user's approval, and reports how they are going. */
@Service
public class WoodpeckerService {
    private static final Logger log = LoggerFactory.getLogger(WoodpeckerService.class);
    private static final String AGENTS = "AGENTS";
    private static final String ERROR = "error";
    private static final String RUNNING = "running";
    static final String SUCCESS = "success";
    private static final Set<String> ACTIVE = Set.of("created", "pending", RUNNING, "blocked");
    private static final Set<String> FAILED = Set.of("failure", ERROR, "killed");
    private static final String WAITING = "Waiting to start";

    /** The steps of the repositories' workflow files, and Woodpecker's own first one. */
    private static final Map<String, String> STEP_ACTIVITIES = Map.of(
            "git", "Cloning", "checkout", "Checking out", "build", "Building", "test", "Testing", "deploy", "Deploying");

    /** How the user answered the approval card. */
    public enum Decision {
        APPROVED,
        REJECTED,
        EXPIRED,
        /** The client can't show the card, or asking failed. */
        UNAVAILABLE
    }

    public enum Outcome {
        STARTED,
        /** The same deploy was already running or being started. */
        RUNNING,
        REJECTED,
        EXPIRED,
        FAILED,
        UNKNOWN
    }

    /**
     * One deploy the user asks for.
     *
     * @param agents null or empty for every repository but the agents'
     * @param branch the one the user named, or blank for the working branch
     */
    public record DeployRequest(String pipeline, @Nullable List<String> agents, @Nullable String branch) {
    }

    public record StartAttempt(Outcome outcome, StartResult result) {
        private StartAttempt saying(String more) {
            return new StartAttempt(outcome, new StartResult(result.started(), result.id(), result.name(), result.agents(),
                    result.run(), result.state(), result.createdAt(), result.branch(), result.commit(), result.url(),
                    result.message() + " " + more));
        }
    }

    private final WoodpeckerClient woodpeckerClient;
    private final WoodpeckerPipelineCatalog catalog;
    private final WoodpeckerStartClaims claims;
    private final DeploySequenceStore sequences;
    private final String uri;

    public WoodpeckerService(WoodpeckerClient woodpeckerClient, WoodpeckerPipelineCatalog catalog,
                             WoodpeckerStartClaims claims, DeploySequenceStore sequences, @Value("${woodpecker.api.uri}") String uri) {
        this.woodpeckerClient = woodpeckerClient;
        this.catalog = catalog;
        this.claims = claims;
        this.sequences = sequences;
        this.uri = uri;
    }

    // --- starting ------------------------------------------------------------------------------------------

    static boolean isActive(String state) {
        return ACTIVE.contains(state);
    }

    /**
     * Deploys the head of a branch once {@code approval} says so. Of several deploys, all approved at once, it starts the
     * first and leaves the others to the {@link DeploySequencer}.
     *
     * @param requests at least one, in the order to deploy them
     * @throws WoodpeckerFailureException when nothing was started, or, with {@link Kind#UNKNOWN}, when that isn't known
     */
    public StartAttempt start(List<DeployRequest> requests, UUID userId, ZoneId zone, Function<List<Selection>, Decision> approval) {
        try {
            List<Selection> selections = requests.stream()
                    .map(request -> catalog.resolveForStart(request.pipeline(), request.agents(), request.branch()))
                    .toList();
            Selection selection = selections.getFirst();

            if (selections.size() == 1) {
                Optional<StartAttempt> running = running(selection, zone);

                if (running.isPresent()) {
                    return running.get();
                }
            }

            return switch (approval.apply(selections)) {
                case APPROVED -> followed(startApproved(selection, zone), selections, userId, zone);
                case REJECTED -> notStarted(Outcome.REJECTED, selection, "Not approved, so nothing was started.");
                case EXPIRED -> notStarted(Outcome.EXPIRED, selection, "The card expired, so nothing was started.");
                case UNAVAILABLE -> notStarted(Outcome.FAILED, selection,
                        "A deploy needs your approval, and this app can't ask for it. Nothing was started.");
            };
        } catch (WoodpeckerFailureException failure) {
            //Also when a read before the start failed. A start without an answer is UNKNOWN instead.
            throw failure.kind() == Kind.UNREACHABLE ? WoodpeckerFailureException.neverSent() : failure;
        }
    }

    /** Has the other deploys follow the first one's run, also when that was already going on. */
    private StartAttempt followed(StartAttempt first, List<Selection> selections, UUID userId, ZoneId zone) {
        if (selections.size() == 1) {
            return first;
        }

        String others = selections.stream().skip(1).map(Selection::target).collect(Collectors.joining(", then "));

        if (first.outcome() == Outcome.FAILED || first.result().run() == null) {
            return first.saying("So " + others + " wasn't started either.");
        }

        List<Deploy> deploys = new ArrayList<>();
        deploys.add(new Deploy(selections.getFirst(), first.result().run(), null));
        selections.stream().skip(1).forEach(selection -> deploys.add(new Deploy(selection, null, null)));

        try {
            sequences.save(new DeploySequence(UUID.randomUUID(), userId, zone.getId(), Instant.now(), deploys));
        } catch (RuntimeException notSaved) {
            log.error("Could not save which deploys follow run {} of {}", first.result().run(), first.result().name(), notSaved);
            return first.saying("But " + others + " couldn't be queued and won't start by itself.");
        }

        return first.saying("When it has succeeded, this starts by itself: " + others + ".");
    }

    /** Starts what the user has already approved, unless it is running. */
    StartAttempt startApproved(Selection selection, ZoneId zone) {
        long id = selection.pipeline().id();

        if (!claims.claim(id)) {
            return notStarted(Outcome.RUNNING, selection, "A start of " + selection.pipeline().name()
                    + " is already being made, so nothing more was started. Check its status in a minute.");
        }

        boolean keepClaim = false;

        try {
            //Again: the card may have been open for minutes.
            Optional<StartAttempt> running = running(selection, zone);
            return running.isPresent() ? running.get() : send(selection, zone);
        } catch (WoodpeckerFailureException failure) {
            keepClaim = failure.kind() == Kind.UNKNOWN;
            throw failure;
        } finally {
            if (!keepClaim) {
                claims.release(id);
            }
        }
    }

    private StartAttempt send(Selection selection, ZoneId zone) {
        Pipeline pipeline = selection.pipeline();
        List<String> agents = selection.agents();
        String deployed = agents.isEmpty() ? pipeline.name() : String.join(", ", agents);

        //Without AGENTS, every agent would be deployed. The catalog never leaves the selection empty for a start.
        Run run = woodpeckerClient.start(pipeline.id(), new StartOptions(pipeline.branch(), deployed + " (from izzy-bot chat)",
                        agents.isEmpty() ? null : Map.of(AGENTS, String.join(",", agents))))
                .orElseThrow(() -> WoodpeckerFailureException.failed(
                        "Woodpecker found nothing to run for " + deployed + ". Nothing was deployed."));

        if (ERROR.equals(run.status())) {
            return new StartAttempt(Outcome.FAILED, result(false, pipeline, agents, run, zone,
                    "Woodpecker couldn't run the workflow of " + deployed + ". Nothing was deployed."));
        }

        return new StartAttempt(Outcome.STARTED, result(true, pipeline, agents, run, zone,
                "The deploy of " + deployed + " has started. It is not finished yet."));
    }

    /** The run in progress that already deploys this. For agents, only one in which a selected agent isn't done yet. */
    private Optional<StartAttempt> running(Selection selection, ZoneId zone) {
        Pipeline pipeline = selection.pipeline();

        for (Run listed : woodpeckerClient.runs(pipeline.id())) {
            if (!ACTIVE.contains(listed.status())) {
                continue;
            }

            List<String> busy = List.of();

            if (!selection.agents().isEmpty()) {
                Run opened = woodpeckerClient.run(pipeline.id(), listed.number());
                busy = selection.agents().stream()
                        .filter(agent -> stateOf(agent, opened).filter(ACTIVE::contains).isPresent())
                        .toList();

                if (busy.isEmpty()) {
                    continue;
                }
            }

            return Optional.of(new StartAttempt(Outcome.RUNNING, result(false, pipeline, busy, listed, zone,
                    "Nothing was started: run " + listed.number() + " already deploys "
                            + (busy.isEmpty() ? pipeline.name() : String.join(", ", busy)) + " and is " + listed.status() + ".")));
        }

        return Optional.empty();
    }

    private static StartAttempt notStarted(Outcome outcome, Selection selection, String message) {
        return new StartAttempt(outcome, new StartResult(false, selection.pipeline().id(), selection.pipeline().name(),
                orNull(selection.agents()), null, null, null, selection.pipeline().branch(), null, null, message));
    }

    private StartResult result(boolean started, Pipeline pipeline, List<String> agents, Run run, ZoneId zone, String message) {
        return new StartResult(started, pipeline.id(), pipeline.name(), orNull(agents), run.number(), run.status(),
                time(run.created(), zone), run.branch(), run.commit(), url(pipeline, run), message);
    }

    // --- status --------------------------------------------------------------------------------------------

    /** The pipeline's latest run or, for named agents, the latest run of each. */
    public StatusResult status(String pipelineInput, List<String> agentInputs, ZoneId zone) {
        Selection selection = catalog.resolve(pipelineInput, agentInputs);
        Pipeline pipeline = selection.pipeline();
        List<Run> listed = woodpeckerClient.runs(pipeline.id());

        if (!selection.agents().isEmpty()) {
            return agentStatus(selection, listed, zone);
        }

        if (listed.isEmpty()) {
            return new StatusResult(pipeline.id(), pipeline.name(), pipeline.name() + " has no recent run.", List.of());
        }

        Run latest = woodpeckerClient.run(pipeline.id(), listed.getFirst().number());
        List<AgentState> agents = pipeline.agents().isEmpty() ? List.of() : agentStates(latest);

        return new StatusResult(pipeline.id(), pipeline.name(), null, List.of(runStatus(pipeline, latest, agents, zone)));
    }

    private StatusResult agentStatus(Selection selection, List<Run> listed, ZoneId zone) {
        Pipeline pipeline = selection.pipeline();
        List<String> missing = new ArrayList<>(selection.agents());
        List<RunStatus> runs = new ArrayList<>();

        for (Run candidate : listed) {
            if (missing.isEmpty()) {
                break;
            }

            if (missing.stream().noneMatch(agent -> selects(candidate, agent))) {
                continue;
            }

            Run opened = woodpeckerClient.run(pipeline.id(), candidate.number());
            List<AgentState> found = missing.stream()
                    .flatMap(agent -> stateOf(agent, opened).map(state -> new AgentState(agent, state)).stream())
                    .toList();

            if (!found.isEmpty()) {
                runs.add(runStatus(pipeline, opened, found, zone));
                missing.removeAll(found.stream().map(AgentState::name).toList());
            }
        }

        return new StatusResult(pipeline.id(), pipeline.name(),
                missing.isEmpty() ? null : "No recent run of " + String.join(", ", missing) + ".", runs);
    }

    private RunStatus runStatus(Pipeline pipeline, Run run, List<AgentState> agents, ZoneId zone) {
        return new RunStatus(run.number(), run.status(), time(run.created(), zone), time(run.updated(), zone),
                run.branch(), run.commit(), url(pipeline, run), orNull(agents));
    }

    // --- progress ------------------------------------------------------------------------------------------

    /** One run of a known pipeline, for a progress display. */
    public RunProgress progress(long repositoryId, long number, ZoneId zone) {
        Pipeline pipeline = catalog.resolve(String.valueOf(repositoryId), null).pipeline();
        Run run = woodpeckerClient.run(pipeline.id(), number);
        List<AgentState> agents = pipeline.agents().isEmpty() ? List.of() : agentStates(run);

        return new RunProgress(pipeline.id(), pipeline.name(), run.number(), run.status(), percent(run), activity(run),
                time(run.created(), zone), time(run.finished(), zone), run.branch(), run.commit(), url(pipeline, run),
                orNull(agents), orNull(stages(run, zone)), next(pipeline.id(), number));
    }

    private NextDeploy next(long repositoryId, long number) {
        for (DeploySequence sequence : sequences.all()) {
            List<Deploy> deploys = sequence.deploys();

            for (int index = 1; index < deploys.size(); index++) {
                Deploy before = deploys.get(index - 1);

                if (before.run() != null && before.run() == number && before.selection().pipeline().id() == repositoryId) {
                    Deploy next = deploys.get(index);
                    return new NextDeploy(next.selection().pipeline().id(), next.selection().target(), next.run(), next.message());
                }
            }
        }

        return null;
    }

    private static List<Stage> stages(Run run, ZoneId zone) {
        Map<String, List<Step>> byName = new LinkedHashMap<>();
        run.workflows().stream().flatMap(workflow -> workflow.steps().stream())
                .forEach(step -> byName.computeIfAbsent(step.name(), _ -> new ArrayList<>()).add(step));

        return byName.entrySet().stream().map(stage -> stage(stage.getKey(), stage.getValue(), zone)).toList();
    }

    private static Stage stage(String name, List<Step> steps, ZoneId zone) {
        int done = (int) steps.stream().filter(step -> !ACTIVE.contains(step.state())).count();
        long started = steps.stream().mapToLong(Step::started).filter(time -> time > 0).min().orElse(0);
        long finished = done < steps.size() ? 0 : steps.stream().mapToLong(Step::finished).max().orElse(0);

        return new Stage(name, stageState(steps, done), done, steps.size(), time(started, zone), time(finished, zone));
    }

    private static String stageState(List<Step> steps, int done) {
        List<String> states = steps.stream().map(Step::state).toList();
        Optional<String> failed = states.stream().filter(FAILED::contains).findFirst();

        if (failed.isPresent()) {
            return failed.get();
        }

        if (done < steps.size()) {
            return done > 0 || states.contains(RUNNING) ? RUNNING : states.getFirst();
        }

        return states.contains(SUCCESS) ? SUCCESS : states.getFirst();
    }

    private static int percent(Run run) {
        if (SUCCESS.equals(run.status())) {
            return 100;
        }

        List<Step> steps = run.workflows().stream().flatMap(workflow -> workflow.steps().stream()).toList();

        if (steps.isEmpty()) {
            return 0;
        }

        long done = steps.stream().filter(step -> !ACTIVE.contains(step.state())).count();
        return (int) Math.min(99, done * 100 / steps.size());
    }

    private static String activity(Run run) {
        if (!ACTIVE.contains(run.status())) {
            return SUCCESS.equals(run.status()) ? null : firstStep(run, FAILED).orElse(null);
        }

        if ("blocked".equals(run.status())) {
            return "Waiting for approval in Woodpecker";
        }

        //Between two steps none is running, so the next one is named.
        boolean begun = run.workflows().stream().flatMap(workflow -> workflow.steps().stream())
                .anyMatch(step -> !ACTIVE.contains(step.state()));

        return firstStep(run, Set.of(RUNNING))
                .or(() -> begun ? firstStep(run, ACTIVE) : Optional.empty())
                .orElse(WAITING);
    }

    private static Optional<String> firstStep(Run run, Set<String> states) {
        for (Workflow workflow : run.workflows()) {
            for (Step step : workflow.steps()) {
                if (states.contains(step.state())) {
                    String activity = STEP_ACTIVITIES.getOrDefault(step.name(), "Working on");
                    boolean named = run.workflows().size() > 1 || !STEP_ACTIVITIES.containsKey(step.name());
                    return Optional.of(named ? activity + " " + workflow.name() : activity);
                }
            }
        }

        return Optional.empty();
    }

    // --- runs ----------------------------------------------------------------------------------------------

    /** The agent's state in a run; empty when the run leaves the agent out. */
    private static Optional<String> stateOf(String agent, Run run) {
        //A run that was only just created, or whose workflow files are broken, has no workflows.
        if (run.workflows().isEmpty()) {
            return selects(run, agent) ? Optional.of(run.status()) : Optional.empty();
        }

        return run.workflows().stream()
                .filter(workflow -> agent.equals(workflow.name()))
                .map(Workflow::state)
                .findFirst();
    }

    /** Whether a run was started for the agent, by the same rule as the agents' workflow files. */
    private static boolean selects(Run run, String agent) {
        if (StringUtils.isNotEmpty(run.selectedWorkflow()) && !agent.equals(run.selectedWorkflow())) {
            return false;
        }

        String agents = run.variables() == null ? null : run.variables().get(AGENTS);

        if (StringUtils.isEmpty(agents)) {
            return true;
        }

        List<String> names = List.of(agents.split("[ ,]+"));
        return names.contains("all") || names.contains(agent);
    }

    private String url(Pipeline pipeline, Run run) {
        return uri + "/repos/" + pipeline.id() + "/pipeline/" + run.number();
    }

    private static List<AgentState> agentStates(Run run) {
        return run.workflows().stream()
                .map(workflow -> new AgentState(workflow.name(), workflow.state()))
                .toList();
    }

    private static String time(long unixSeconds, ZoneId zone) {
        return unixSeconds == 0 ? null
                : DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(Instant.ofEpochSecond(unixSeconds).atZone(zone));
    }

    private static <T> List<T> orNull(List<T> list) {
        return list.isEmpty() ? null : list;
    }
}
