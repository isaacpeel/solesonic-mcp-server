package com.solesonic.mcp.config.tavily;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import reactor.core.publisher.Mono;

import java.util.Set;

/**
 * Repeats a request with the backup key when Tavily refuses the first key because its plan's limit is reached. The
 * first key is tried on every request, so it is used again once its credits renew.
 */
public class TavilyBackupKeyFilter implements ExchangeFilterFunction {
    private static final Logger log = LoggerFactory.getLogger(TavilyBackupKeyFilter.class);

    /**
     * The plan's usage limit and the pay-as-you-go limit; 429 is only too many requests at once.
     */
    private static final Set<Integer> LIMIT_REACHED = Set.of(432, 433);

    private final String backupApiKey;

    public TavilyBackupKeyFilter(String backupApiKey) {
        this.backupApiKey = backupApiKey;
    }

    @Override
    public Mono<ClientResponse> filter(ClientRequest request, ExchangeFunction next) {
        return next.exchange(request).flatMap(response -> {
            int status = response.statusCode().value();

            if (!LIMIT_REACHED.contains(status) || backupApiKey.isBlank()) {
                return Mono.just(response);
            }

            log.warn("Tavily {}: the plan's limit is reached ({}), using the backup key", request.url().getPath(), status);

            ClientRequest withBackupKey = ClientRequest.from(request)
                    .headers(httpHeaders -> httpHeaders.setBearerAuth(backupApiKey))
                    .build();

            return response.releaseBody().then(next.exchange(withBackupKey));
        });
    }
}
