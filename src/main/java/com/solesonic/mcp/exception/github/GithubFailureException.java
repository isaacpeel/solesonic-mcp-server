package com.solesonic.mcp.exception.github;

import com.solesonic.mcp.exception.McpToolFailureException;

/**
 * A GitHub call that failed, with the message the user sees and what is known about the outcome.
 */
public class GithubFailureException extends McpToolFailureException {

    public enum Outcome {
        /** GitHub or the missing connection refused it; nothing was changed. */
        DENIED,
        /** It failed and nothing was changed. */
        FAILED,
        /** It was sent and no answer came back, so GitHub may have done it. */
        UNKNOWN
    }

    private static final int NOT_FOUND = 404;
    private static final int CONFLICT = 409;

    private final Outcome outcome;
    private final int status;

    private GithubFailureException(Outcome outcome, int status, String message) {
        super(message);
        this.outcome = outcome;
        this.status = status;
    }

    public Outcome outcome() {
        return outcome;
    }

    public boolean isNotFound() {
        return status == NOT_FOUND;
    }

    public boolean isConflict() {
        return status == CONFLICT;
    }

    public static GithubFailureException notConnected() {
        return new GithubFailureException(Outcome.DENIED, 401,
                "Your GitHub account isn't connected. Connect it in Solesonic settings.");
    }

    public static GithubFailureException notFound() {
        return new GithubFailureException(Outcome.DENIED, NOT_FOUND,
                "Permission denied or not found: your GitHub account may not have access to this repository or item. "
                        + "If it belongs to an organization, an owner may need to approve izzy-bot.");
    }

    public static GithubFailureException refused() {
        return new GithubFailureException(Outcome.DENIED, 403,
                "GitHub refused this for your account. Nothing was changed. "
                        + "If the repository belongs to an organization, an owner may need to approve izzy-bot.");
    }

    public static GithubFailureException rateLimited() {
        return new GithubFailureException(Outcome.FAILED, 429, "GitHub is limiting requests. Try again later.");
    }

    /** GitHub understood the request and said no, in its own words. */
    public static GithubFailureException rejected(int status, String reason) {
        return new GithubFailureException(Outcome.FAILED, status, reason + " Nothing was changed.");
    }

    public static GithubFailureException unavailable() {
        return new GithubFailureException(Outcome.FAILED, 503,
                "GitHub is unavailable right now. Nothing was changed. Try again later.");
    }

    public static GithubFailureException readTimedOut() {
        return new GithubFailureException(Outcome.FAILED, 0, "The request to GitHub timed out. Try again.");
    }

    public static GithubFailureException notSent() {
        return new GithubFailureException(Outcome.FAILED, 0,
                "GitHub couldn't be reached in time. Nothing was changed. Try again.");
    }

    public static GithubFailureException outcomeUnknown() {
        return new GithubFailureException(Outcome.UNKNOWN, 0,
                "GitHub didn't confirm this. It may have gone through, so check GitHub before retrying.");
    }
}
