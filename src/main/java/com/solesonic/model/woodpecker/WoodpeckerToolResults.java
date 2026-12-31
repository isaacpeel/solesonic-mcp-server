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
     * The deploy that follows a run.
     *
     * @param id      its pipeline's
     * @param run     null until it is started, which is when the run before it has succeeded
     * @param message why it wasn't started; null otherwise
     */
    public record NextDeploy(long id, String name, Long run, String message) {
    }

    /**
     * One run, for a progress display.
     *
     * @param progress 0 to 100: the share of its steps that are done
     * @param activity what it is doing, such as "Testing nba-agent"; for one that failed, what it was doing then; null
     *                 when it succeeded
     * @param stages   its stages in order; null while Woodpecker hasn't created them yet
     * @param next     the deploy approved to follow it; null when there is none
     */
    public record RunProgress(long id, String name, long run, String state, int progress, String activity,
                              String createdAt, String finishedAt, String branch, String commit, String url,
                              List<AgentState> agents, List<Stage> stages, NextDeploy next) {
    }

    public record AgentState(String name, String state) {
    }

    /**
     * The steps of one name in all of a run's workflows, such as every agent's build.
     *
     * @param state      Woodpecker's own; running from its first step's start to its last one's end, unless one failed
     * @param done       how many of its steps have ended
     * @param finishedAt null until all of them have ended
     */
    public record Stage(String name, String state, int done, int total, String startedAt, String finishedAt) {
    }
}
