package com.solesonic.service.woodpecker;

import com.solesonic.service.woodpecker.WoodpeckerPipelineCatalog.Selection;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Deploys that the user approved together, to be started one after the other.
 *
 * @param zone    the caller's time zone
 * @param updated when the last of them was started or given up
 */
public record DeploySequence(UUID id, UUID userId, String zone, Instant updated, List<Deploy> deploys) {

    /**
     * @param run     null until it is started
     * @param message why it wasn't started; null otherwise
     */
    public record Deploy(Selection selection, Long run, String message) {
    }

    /** The place of the deploy to start next, or -1 when there is none: all are started, or one was given up. */
    int next() {
        for (int index = 0; index < deploys.size(); index++) {
            if (deploys.get(index).run() == null) {
                return deploys.get(index).message() == null ? index : -1;
            }
        }

        return -1;
    }

    DeploySequence with(int index, Long run, String message, Instant now) {
        List<Deploy> changed = new ArrayList<>(deploys);
        changed.set(index, new Deploy(deploys.get(index).selection(), run, message));
        return new DeploySequence(id, userId, zone, now, List.copyOf(changed));
    }
}
