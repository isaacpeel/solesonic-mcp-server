package com.solesonic.mcp.security.github;

import com.solesonic.mcp.exception.github.GithubFailureException;
import com.solesonic.mcp.security.identity.CallerIdentity;
import com.solesonic.service.github.GithubTokenBrokerService;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import reactor.core.publisher.Mono;

import java.util.Optional;

import static org.springframework.http.HttpStatus.UNAUTHORIZED;

/**
 * Puts the calling user's GitHub token on every GitHub request. The caller comes from the request's
 * {@link CallerIdentity} attribute; a request without one isn't sent.
 * <p>
 * After a {@code 401} it asks the broker once more and repeats the request once. That covers a token llm-api has just
 * renewed, and is safe for a write because GitHub did nothing.
 */
@Component
public class GithubRequestAuthorizationFilter implements ExchangeFilterFunction {

    private final GithubTokenBrokerService githubTokenBrokerService;

    public GithubRequestAuthorizationFilter(GithubTokenBrokerService githubTokenBrokerService) {
        this.githubTokenBrokerService = githubTokenBrokerService;
    }

    @Override
    public Mono<ClientResponse> filter(ClientRequest request, ExchangeFunction next) {
        CallerIdentity callerIdentity = CallerIdentity.from(request).orElse(null);

        if (callerIdentity == null) {
            return Mono.error(new IllegalStateException("No caller identity attached to the GitHub request"));
        }

        return send(request, next, callerIdentity).flatMap(response -> {
            if (!UNAUTHORIZED.equals(response.statusCode())) {
                return Mono.just(response);
            }

            GithubWriteAttempt.from(request).ifPresent(GithubWriteAttempt::refused);

            return response.releaseBody().then(Mono.defer(() -> send(request, next, callerIdentity)));
        });
    }

    private Mono<ClientResponse> send(ClientRequest request, ExchangeFunction next, CallerIdentity callerIdentity) {
        return githubTokenBrokerService.accessToken(callerIdentity.userId()).flatMap(accessToken -> {
            Optional<GithubWriteAttempt> attempt = GithubWriteAttempt.from(request);

            if (attempt.isPresent() && !attempt.get().send()) {
                return Mono.error(GithubFailureException.notSent());
            }

            return next.exchange(ClientRequest.from(request)
                    .headers(headers -> headers.setBearerAuth(accessToken))
                    .build());
        });
    }
}
