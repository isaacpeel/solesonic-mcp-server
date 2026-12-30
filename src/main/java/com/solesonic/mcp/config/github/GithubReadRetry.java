package com.solesonic.mcp.config.github;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.core.publisher.Mono;
import reactor.util.retry.Retry;

/**
 * Retries a GET once when the connection failed under it, usually a pooled connection that GitHub had closed. Writes
 * are never retried: one that reached GitHub must not run twice.
 */
public final class GithubReadRetry implements ExchangeFilterFunction {
    private static final Logger log = LoggerFactory.getLogger(GithubReadRetry.class);

    @Override
    public Mono<ClientResponse> filter(ClientRequest request, ExchangeFunction next) {
        if (!HttpMethod.GET.equals(request.method())) {
            return next.exchange(request);
        }

        return Mono.defer(() -> next.exchange(request))
                .retryWhen(Retry.max(1)
                        .filter(WebClientRequestException.class::isInstance)
                        .onRetryExhaustedThrow((_, signal) -> signal.failure())
                        .doBeforeRetry(_ -> log.info("Retrying a GitHub read once: the connection failed")));
    }
}
