package com.solesonic.mcp.security.github;

import org.springframework.web.reactive.function.client.ClientRequest;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Whether one write has left for GitHub. When the time limit ends the call, this tells "nothing was changed" from "it
 * may have gone through": either {@link #send()} or {@link #abandon()} wins, never both.
 */
public final class GithubWriteAttempt {

    public static final String REQUEST_ATTRIBUTE = GithubWriteAttempt.class.getName();

    private enum State { WAITING, SENT, ABANDONED }

    private final AtomicReference<State> state = new AtomicReference<>(State.WAITING);

    static Optional<GithubWriteAttempt> from(ClientRequest request) {
        return request.attribute(REQUEST_ATTRIBUTE)
                .filter(GithubWriteAttempt.class::isInstance)
                .map(GithubWriteAttempt.class::cast);
    }

    /** Called just before the request leaves; false when the call was already given up. */
    boolean send() {
        return state.compareAndSet(State.WAITING, State.SENT);
    }

    /** GitHub refused the token, so the write didn't happen and may be sent again. */
    void refused() {
        state.compareAndSet(State.SENT, State.WAITING);
    }

    /** Gives the write up; false when it has already been sent. */
    public boolean abandon() {
        return state.compareAndSet(State.WAITING, State.ABANDONED);
    }
}
