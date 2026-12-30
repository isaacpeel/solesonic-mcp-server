package com.solesonic.mcp.exception.woodpecker;

import com.solesonic.mcp.exception.McpToolFailureException;

/** A Woodpecker request that failed or couldn't be made, with the message the user sees. */
public class WoodpeckerFailureException extends McpToolFailureException {

    public enum Kind {
        /** What was asked for doesn't exist, or can't be asked for like that. */
        NOT_FOUND,
        /** No connection, or no answer to a read in time. */
        UNREACHABLE,
        /** Woodpecker answered, but not with a success. */
        FAILED,
        /** A start was sent and never confirmed, so it may have happened. */
        UNKNOWN
    }

    private final Kind kind;

    private WoodpeckerFailureException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }

    public static WoodpeckerFailureException notFound(String message) {
        return new WoodpeckerFailureException(Kind.NOT_FOUND, message);
    }

    public static WoodpeckerFailureException unreachable() {
        return new WoodpeckerFailureException(Kind.UNREACHABLE, "Woodpecker can't be reached right now.");
    }

    public static WoodpeckerFailureException neverSent() {
        return new WoodpeckerFailureException(Kind.UNREACHABLE, "Woodpecker can't be reached right now. Nothing was started.");
    }

    public static WoodpeckerFailureException accessRefused() {
        return failed("Woodpecker refused izzy-bot's access. Its token needs to be replaced.");
    }

    public static WoodpeckerFailureException answered(String error) {
        return failed("Woodpecker answered with an error (" + error + "). Try again later.");
    }

    public static WoodpeckerFailureException failed(String message) {
        return new WoodpeckerFailureException(Kind.FAILED, message);
    }

    public static WoodpeckerFailureException notConfirmed() {
        return new WoodpeckerFailureException(Kind.UNKNOWN,
                "Woodpecker didn't confirm this. It may have started, so check its status before trying again.");
    }
}
