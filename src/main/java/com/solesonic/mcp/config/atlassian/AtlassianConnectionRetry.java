package com.solesonic.mcp.config.atlassian;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import reactor.core.publisher.Mono;
import reactor.util.retry.Retry;

import java.io.IOException;

/**
 * Retries a Jira read once when the connection failed under it (Atlassian closed a pooled connection the client
 * still thought was open: "Connection reset by peer"). Reads are GETs and the two search POSTs, which change
 * nothing; writes are never retried here, since a write that reached Jira must not run twice (the agents' idempotency
 * keys cover their own retries). The pool's idle timeout (AtlassianClientConfig) keeps this rare.
 */
public final class AtlassianConnectionRetry implements ExchangeFilterFunction {
    private static final Logger log = LoggerFactory.getLogger(AtlassianConnectionRetry.class);

    @Override
    public Mono<ClientResponse> filter(ClientRequest request, ExchangeFunction next) {
        if (!isRead(request)) {
            return next.exchange(request);
        }

        return Mono.defer(() -> next.exchange(request))
                .retryWhen(Retry.max(1)
                        .filter(AtlassianConnectionRetry::connectionFailure)
                        .doBeforeRetry(signal -> log.info("Retrying {} {} once: the connection failed ({})",
                                request.method(), request.url().getPath(), signal.failure().getMessage())));
    }

    static boolean isRead(ClientRequest request) {
        String path = request.url().getPath();
        return HttpMethod.GET.equals(request.method())
                || (HttpMethod.POST.equals(request.method())
                && (path.endsWith("/search/jql") || path.endsWith("/search/approximate-count")));
    }

    static boolean connectionFailure(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof IOException) {
                return true;
            }
            if (cause.getCause() == cause) {
                break;
            }
        }

        return false;
    }
}
