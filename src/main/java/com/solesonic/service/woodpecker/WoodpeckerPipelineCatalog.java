package com.solesonic.service.woodpecker;

import com.solesonic.mcp.exception.woodpecker.WoodpeckerFailureException;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * The deploy pipelines: the configured repositories with their live branches, their IDs from Woodpecker and, for the
 * agents' repository, its agents. Finds the one a user means.
 */
@Component
public class WoodpeckerPipelineCatalog {
    private static final Duration KEPT = Duration.ofMinutes(5);
    private static final String ALL = "all";
    private static final String AGENT_SUFFIX = "-agent";
    private static final int MAX_SHOWN_INPUT = 100;

    /** @param agents the agents it deploys; empty for every repository but the agents' */
    public record Pipeline(long id, String name, String branch, List<String> agents) {
    }

    /** @param agents the ones asked for, by their full names; empty when none was named */
    public record Selection(Pipeline pipeline, List<String> agents) {
    }

    private record Snapshot(Instant readAt, List<Pipeline> pipelines, Map<String, WoodpeckerFailureException> unread) {
    }

    /** One repository's outcome: a pipeline or a failure. */
    private record Read(String name, Pipeline pipeline, WoodpeckerFailureException failure) {
    }

    private final WoodpeckerClient woodpeckerClient;
    private final String owner;
    private final String agentsRepository;
    private final Map<String, String> branches = new LinkedHashMap<>();
    private final Clock clock;
    private volatile Snapshot snapshot;

    @Autowired
    public WoodpeckerPipelineCatalog(WoodpeckerClient woodpeckerClient,
                                     @Value("${woodpecker.owner}") String owner,
                                     @Value("${woodpecker.agents-repository}") String agentsRepository,
                                     @Value("${woodpecker.repositories}") List<String> repositories) {
        this(woodpeckerClient, owner, agentsRepository, repositories, Clock.systemUTC());
    }

    /** @param repositories each as {@code name:live-branch} */
    public WoodpeckerPipelineCatalog(WoodpeckerClient woodpeckerClient, String owner, String agentsRepository,
                                     List<String> repositories, Clock clock) {
        this.woodpeckerClient = woodpeckerClient;
        this.owner = owner;
        this.agentsRepository = agentsRepository;
        this.clock = clock;

        for (String repository : repositories) {
            String name = StringUtils.substringBefore(repository, ":").strip();
            String branch = StringUtils.substringAfter(repository, ":").strip();

            if (name.isEmpty() || branch.isEmpty()) {
                throw new IllegalArgumentException("woodpecker.repositories needs name:branch, not '" + repository + "'");
            }

            branches.put(name, branch);
        }
    }

    /** What a status question is about. For the agents' repository, no agents means its latest run. */
    public Selection resolve(String pipeline, List<String> agents) {
        return resolve(pipeline, agents, false);
    }

    /** What to deploy. The agents' repository needs a selection, because without one Woodpecker deploys every agent. */
    public Selection resolveForStart(String pipeline, List<String> agents) {
        return resolve(pipeline, agents, true);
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
        List<Read> reads = Flux.fromIterable(branches.entrySet())
                .flatMapSequential(repository -> Mono.fromCallable(() -> read(repository.getKey(), repository.getValue()))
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

    private Read read(String name, String branch) {
        try {
            long id = woodpeckerClient.repository(owner, name).id();
            List<String> agents = name.equals(agentsRepository)
                    ? woodpeckerClient.workflows(id, branch).stream().sorted().toList()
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

        String thePipelines = " The pipelines are: " + String.join(", ", branches.keySet()) + ".";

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
