package com.solesonic.service.woodpecker;

import com.solesonic.mcp.exception.woodpecker.WoodpeckerFailureException;
import com.solesonic.mcp.exception.woodpecker.WoodpeckerFailureException.Kind;
import com.solesonic.model.woodpecker.WoodpeckerApi.Run;
import com.solesonic.service.woodpecker.DeploySequence.Deploy;
import com.solesonic.service.woodpecker.WoodpeckerPipelineCatalog.Selection;
import com.solesonic.service.woodpecker.WoodpeckerService.Outcome;
import com.solesonic.service.woodpecker.WoodpeckerService.StartAttempt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

/** Starts each deploy of a {@link DeploySequence} once the one before it has succeeded, and gives up the rest when it hasn't. */
@Component
public class DeploySequencer {
    private static final Logger log = LoggerFactory.getLogger(DeploySequencer.class);

    /** An approval doesn't last forever: after an outage of this length, the user has to ask again. */
    static final Duration LONGEST_WAIT = Duration.ofHours(2);
    /** How long a finished sequence is kept, for the cards in chats that were closed meanwhile. */
    static final Duration KEPT = Duration.ofDays(7);

    private final DeploySequenceStore store;
    private final WoodpeckerService woodpeckerService;
    private final WoodpeckerClient woodpeckerClient;
    private final Clock clock;

    @Autowired
    public DeploySequencer(DeploySequenceStore store, WoodpeckerService woodpeckerService, WoodpeckerClient woodpeckerClient) {
        this(store, woodpeckerService, woodpeckerClient, Clock.systemUTC());
    }

    public DeploySequencer(DeploySequenceStore store, WoodpeckerService woodpeckerService, WoodpeckerClient woodpeckerClient, Clock clock) {
        this.store = store;
        this.woodpeckerService = woodpeckerService;
        this.woodpeckerClient = woodpeckerClient;
        this.clock = clock;
    }

    @Scheduled(initialDelayString = "${woodpecker.sequence.interval}", fixedDelayString = "${woodpecker.sequence.interval}")
    public void advance() {
        try {
            for (DeploySequence sequence : store.all()) {
                advance(sequence);
            }
        } catch (RuntimeException failure) {
            log.warn("Could not go on with the deploy sequences; trying again shortly: {}", failure.toString());
        }
    }

    private void advance(DeploySequence sequence) {
        Instant now = clock.instant();
        int next = sequence.next();

        if (next < 1) {
            if (now.isAfter(sequence.updated().plus(KEPT))) {
                store.remove(sequence.id());
            }

            return;
        }

        if (now.isAfter(sequence.updated().plus(LONGEST_WAIT))) {
            giveUp(sequence, next, "wasn't started, because the deploy before it took too long.");
            return;
        }

        try {
            Deploy before = sequence.deploys().get(next - 1);
            Run run = woodpeckerClient.run(before.selection().pipeline().id(), before.run());

            if (WoodpeckerService.isActive(run.status())) {
                return;
            }

            if (!WoodpeckerService.SUCCESS.equals(run.status())) {
                giveUp(sequence, next, "wasn't started, because the deploy of " + before.selection().target() + " didn't succeed.");
                return;
            }
        } catch (WoodpeckerFailureException notRead) {
            return;
        }

        start(sequence, next);
    }

    private void start(DeploySequence sequence, int next) {
        Selection selection = sequence.deploys().get(next).selection();

        try {
            StartAttempt attempt = woodpeckerService.startApproved(selection, ZoneId.of(sequence.zone()));

            if (attempt.outcome() == Outcome.FAILED) {
                audit(sequence, selection, attempt.result().run(), Outcome.FAILED);
                giveUp(sequence, next, "wasn't deployed. " + attempt.result().message());
            } else if (attempt.result().run() != null) {
                //Also one already running: this server may have stopped right after it started it.
                store.save(sequence.with(next, attempt.result().run(), null, clock.instant()));
                audit(sequence, selection, attempt.result().run(), attempt.outcome());
            }
        } catch (WoodpeckerFailureException failure) {
            if (failure.kind() == Kind.UNREACHABLE) {
                return;
            }

            audit(sequence, selection, null, failure.kind() == Kind.UNKNOWN ? Outcome.UNKNOWN : Outcome.FAILED);
            giveUp(sequence, next, "couldn't be started. " + failure.getMessage());
        }
    }

    private void giveUp(DeploySequence sequence, int next, String why) {
        store.save(sequence.with(next, null, sequence.deploys().get(next).selection().target() + " " + why, clock.instant()));
    }

    private static void audit(DeploySequence sequence, Selection selection, Long run, Outcome outcome) {
        DeployAudit.started(sequence.userId(), selection.pipeline().name(), selection.agents(), selection.pipeline().branch(), run, outcome);
    }
}
