package com.solesonic.model.woodpecker;

import java.util.List;

/**
 * What the deploy tools return. {@code id} is the pipeline's Woodpecker repository ID and {@code run} the number of one
 * run. Times are ISO-8601 with the offset of the caller's time zone.
 */
public final class WoodpeckerToolResults {

    private WoodpeckerToolResults() {
    }

    public record StartResult(boolean started, long id, String name, List<String> agents, Long run, String state,
                              String createdAt, String branch, String commit, String url, String message) {
    }

    public record StatusResult(long id, String name, String message, List<RunStatus> runs) {
    }

    public record RunStatus(long run, String state, String createdAt, String updatedAt, String branch, String commit,
                            String url, List<AgentState> agents) {
    }

    /**
     * One run, for a progress display.
     *
     * @param progress 0 to 100: the share of its steps that are done
     * @param activity what it is doing, such as "Testing nba-agent"; for one that failed, what it was doing then; null
     *                 when it succeeded
     */
    public record RunProgress(long id, String name, long run, String state, int progress, String activity,
                              String createdAt, String finishedAt, String branch, String commit, String url,
                              List<AgentState> agents) {
    }

    public record AgentState(String name, String state) {
    }
}
