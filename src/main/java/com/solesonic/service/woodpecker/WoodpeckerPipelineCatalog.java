package com.solesonic.service.woodpecker;

import com.solesonic.mcp.exception.woodpecker.WoodpeckerFailureException;
import com.solesonic.model.woodpecker.WoodpeckerApi.Repository;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The deploy pipelines: the configured repositories with their IDs from Woodpecker and, for the agents' repository, its agents.
 * Finds the one a user means, and the branch to deploy: the one they name, else the working branch, which is the branch with the
 * highest version for a name, such as {@code 2.1.1}, or the default branch where no branch is named after a version.
 */
@Component
public class WoodpeckerPipelineCatalog {
    private static final Duration KEPT = Duration.ofMinutes(5);
    private static final String ALL = "all";
    private static final String MAIN = "main";
    private static final String AGENT_SUFFIX = "-agent";
    private static final int MAX_SHOWN_INPUT = 100;
    private static final int MAX_SHOWN_BRANCHES = 20;
    private static final Pattern VERSION = Pattern.compile("v?(\\d{1,9}(?:\\.\\d{1,9})+)");

    /**
     * @param branch what is deployed; for a status, the default branch
     * @param agents the agents it deploys; empty for every repository but the agents'
     */
    public record Pipeline(long id, String name, String branch, List<String> agents) {
        Pipeline on(String otherBranch) {
            return new Pipeline(id, name, otherBranch, agents);
        }
    }

    /** @param agents the ones asked for, by their full names; empty when none was named */
    public record Selection(Pipeline pipeline, List<String> agents) {
        /** What it deploys, by name: the agents or else the pipeline. */
        public String target() {
            return agents.isEmpty() ? pipeline.name() : String.join(", ", agents);
        }
    }

    private record Snapshot(Instant readAt, List<Pipeline> pipelines, Map<String, WoodpeckerFailureException> unread) {
    }

    /** One repository's outcome: a pipeline or a failure. */
    private record Read(String name, Pipeline pipeline, WoodpeckerFailureException failure) {
    }

    private final WoodpeckerClient woodpeckerClient;
    private final String owner;
    private final String agentsRepository;
    private final List<String> repositories;
    private final Clock clock;
    private volatile Snapshot snapshot;

    @Autowired
    public WoodpeckerPipelineCatalog(WoodpeckerClient woodpeckerClient,
                                     @Value("${woodpecker.owner}") String owner,
                                     @Value("${woodpecker.agents-repository}") String agentsRepository,
                                     @Value("${woodpecker.repositories}") List<String> repositories) {
        this(woodpeckerClient, owner, agentsRepository, repositories, Clock.systemUTC());
    }

    public WoodpeckerPipelineCatalog(WoodpeckerClient woodpeckerClient, String owner, String agentsRepository,
                                     List<String> repositories, Clock clock) {
        this.woodpeckerClient = woodpeckerClient;
        this.owner = owner;
        this.agentsRepository = agentsRepository;
        this.clock = clock;
        this.repositories = repositories.stream().map(String::strip).toList();
    }

    /** What a status question is about. For the agents' repository, no agents means its latest run. */
    public Selection resolve(String pipeline, List<String> agents) {
        return resolve(pipeline, agents, false);
    }

    /**
     * What to deploy. The agents' repository needs a selection, because without one Woodpecker deploys every agent.
     *
     * @param branch the one the user named, or blank for the working branch. Always looked up, never kept: it may be minutes old
     */
    public Selection resolveForStart(String pipeline, List<String> agents, String branch) {
        Selection selection = resolve(pipeline, agents, true);
        Pipeline found = selection.pipeline();
        List<String> branches = woodpeckerClient.branches(found.id());

        return new Selection(found.on(StringUtils.isBlank(branch)
                ? workingBranch(branches, found.branch())
                : named(branch.strip(), branches, found.name())), selection.agents());
    }

    private static String workingBranch(List<String> branches, String defaultBranch) {
        return branches.stream()
                .filter(branch -> VERSION.matcher(branch).matches())
                .max(Comparator.comparing(WoodpeckerPipelineCatalog::version, Arrays::compare))
                .orElse(defaultBranch);
    }

    /** The numbers of a version, so that 2.10 comes after 2.9. */
    private static int[] version(String branch) {
        return Arrays.stream(StringUtils.removeStart(branch, "v").split("\\.")).mapToInt(Integer::parseInt).toArray();
    }

    private static String named(String branch, List<String> branches, String repository) {
        return branches.stream()
                .filter(branch::equals)
                .findFirst()
                .or(() -> branches.stream().filter(branch::equalsIgnoreCase).findFirst())
                .orElseThrow(() -> WoodpeckerFailureException.notFound(repository + " has no branch '" + shown(branch)
                        + "'. Nothing was started. Its branches are: "
                        + branches.stream().limit(MAX_SHOWN_BRANCHES).collect(Collectors.joining(", "))
                        + (branches.size() > MAX_SHOWN_BRANCHES ? ", ..." : "") + "."));
    }

    private Selection resolve(String pipeline, List<String> agents, boolean starting) {
        Snapshot kept = snapshot;

        if (kept != null && clock.instant().isBefore(kept.readAt().plus(KEPT))) {
            try {
                return select(kept, pipeline, agents, starting);
            } catch (WoodpeckerFailureException failure) {
                //It may be new, or Woodpecker may be back: read once more below.
            }
        }

        return select(read(), pipeline, agents, starting);
    }

    private Snapshot read() {
        List<Read> reads = Flux.fromIterable(repositories)
                .flatMapSequential(repository -> Mono.fromCallable(() -> read(repository))
                        .subscribeOn(Schedulers.boundedElastic()))
                .collectList()
                .block();

        List<Pipeline> pipelines = Objects.requireNonNull(reads).stream().map(Read::pipeline).filter(Objects::nonNull).toList();
        Map<String, WoodpeckerFailureException> unread = new LinkedHashMap<>();
        reads.stream().filter(read -> read.failure() != null).forEach(read -> unread.put(read.name(), read.failure()));

        if (pipelines.isEmpty()) {
            throw unread.values().iterator().next();
        }

        snapshot = new Snapshot(clock.instant(), pipelines, unread);
        return snapshot;
    }

    private Read read(String name) {
        try {
            Repository repository = woodpeckerClient.repository(owner, name);
            long id = repository.id();
            String branch = StringUtils.defaultIfBlank(repository.defaultBranch(), MAIN);
            List<String> agents = name.equals(agentsRepository)
                    ? woodpeckerClient.workflows(id, workingBranch(woodpeckerClient.branches(id), branch)).stream().sorted().toList()
                    : List.of();

            return new Read(name, new Pipeline(id, name, branch, agents), null);
        } catch (WoodpeckerFailureException failure) {
            return new Read(name, null, failure);
        }
    }

    private Selection select(Snapshot known, String pipelineInput, List<String> agentInputs, boolean starting) {
        String wanted = normalized(pipelineInput);
        List<String> asked = new ArrayList<>(Optional.ofNullable(agentInputs).orElse(List.of()).stream()
                .filter(StringUtils::isNotBlank)
                .toList());

        Pipeline pipeline = known.pipelines().stream()
                .filter(candidate -> candidate.name().equals(wanted) || String.valueOf(candidate.id()).equals(wanted))
                .findFirst()
                .orElse(null);

        if (pipeline == null) {
            pipeline = known.pipelines().stream()
                    .filter(candidate -> agent(candidate, wanted).isPresent())
                    .findFirst()
                    .orElseThrow(() -> notFound(known, wanted, pipelineInput));
            asked.add(wanted);
        }

        if (!pipeline.name().equals(agentsRepository)) {
            if (!asked.isEmpty()) {
                throw WoodpeckerFailureException.notFound("Only " + agentsRepository + " takes agents. "
                        + pipeline.name() + " is one pipeline: leave the agents out.");
            }

            return new Selection(pipeline, List.of());
        }

        return new Selection(pipeline, agents(pipeline, asked, starting));
    }

    private static List<String> agents(Pipeline pipeline, List<String> asked, boolean starting) {
        String theAgents = " The agents are: " + String.join(", ", pipeline.agents()) + ".";

        if (asked.isEmpty()) {
            if (starting) {
                throw WoodpeckerFailureException.notFound("Which agents? Name one or more, or say all." + theAgents);
            }

            return List.of();
        }

        if (asked.stream().map(WoodpeckerPipelineCatalog::normalized).anyMatch(ALL::equals)) {
            if (asked.size() > 1) {
                throw WoodpeckerFailureException.notFound("Name the agents or say all, not both." + theAgents);
            }

            if (pipeline.agents().isEmpty()) {
                throw WoodpeckerFailureException.notFound("Woodpecker lists no agents for " + pipeline.name() + ".");
            }

            //By name, not as "all": then nothing is deployed that the approval card doesn't show.
            return starting ? pipeline.agents() : List.of();
        }

        List<String> unknown = asked.stream().filter(name -> agent(pipeline, normalized(name)).isEmpty()).toList();

        if (!unknown.isEmpty()) {
            throw WoodpeckerFailureException.notFound("There is no agent '" + shown(String.join("' or '", unknown)) + "'."
                    + (starting ? " Nothing was started." : "") + theAgents);
        }

        return List.copyOf(asked.stream()
                .map(name -> agent(pipeline, normalized(name)).orElseThrow())
                .collect(Collectors.toCollection(TreeSet::new)));
    }

    /** The agent called {@code name}, with or without the {@code -agent} at its end. */
    private static Optional<String> agent(Pipeline pipeline, String name) {
        return pipeline.agents().stream()
                .filter(agent -> agent.equals(name) || agent.equals(name + AGENT_SUFFIX))
                .findFirst();
    }

    private WoodpeckerFailureException notFound(Snapshot known, String wanted, String input) {
        WoodpeckerFailureException itsOwn = known.unread().get(wanted);

        if (itsOwn != null) {
            return itsOwn;
        }

        String thePipelines = " The pipelines are: " + String.join(", ", repositories) + ".";

        return known.unread().isEmpty()
                ? WoodpeckerFailureException.notFound("No deploy pipeline matches '" + shown(input) + "'." + thePipelines)
                : WoodpeckerFailureException.failed("izzy-bot couldn't check every deploy pipeline, so it can't tell whether '"
                        + shown(input) + "' is one. Try again later." + thePipelines);
    }

    private static String normalized(String input) {
        return StringUtils.defaultString(input).strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", "-");
    }

    private static String shown(String input) {
        return StringUtils.abbreviate(StringUtils.defaultString(input).replaceAll("\\p{C}", "").strip(), MAX_SHOWN_INPUT);
    }
}
