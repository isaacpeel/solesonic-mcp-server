package com.solesonic.mcp.config.github;

import com.solesonic.mcp.exception.github.GithubFailureException;
import com.solesonic.model.github.GithubApi.ErrorBody;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import reactor.core.publisher.Mono;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Turns every GitHub answer that isn't a success into a {@link GithubFailureException} with the message for the user.
 */
@Component
public class GithubErrorResponseFilter implements ExchangeFilterFunction {
    private static final Logger log = LoggerFactory.getLogger(GithubErrorResponseFilter.class);

    static final int MAX_REASON_CHARACTERS = 300;

    private final JsonMapper jsonMapper;

    public GithubErrorResponseFilter(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    @Override
    public Mono<ClientResponse> filter(ClientRequest request, ExchangeFunction next) {
        return next.exchange(request).flatMap(response -> {
            if (response.statusCode().is2xxSuccessful()) {
                return Mono.just(response);
            }

            return response.bodyToMono(String.class)
                    .defaultIfEmpty("")
                    .flatMap(body -> Mono.error(failure(request.method(), response, body)));
        });
    }

    private GithubFailureException failure(HttpMethod method, ClientResponse response, String body) {
        int status = response.statusCode().value();
        log.warn("GitHub answered {} to a {}", status, method);

        if ((status == 403 || status == 429) && rateLimited(response.headers().asHttpHeaders(), status)) {
            return GithubFailureException.rateLimited();
        }

        if (status >= 500) {
            return HttpMethod.GET.equals(method)
                    ? GithubFailureException.unavailable()
                    : GithubFailureException.outcomeUnknown();
        }

        return switch (status) {
            case 401 -> GithubFailureException.notConnected();
            case 403 -> GithubFailureException.refused();
            case 404 -> GithubFailureException.notFound();
            //A renamed repository. Redirects aren't followed, so that a write only goes where the caller named.
            case 301, 302, 307, 308 -> GithubFailureException.rejected(status,
                    "This repository has moved. Use its current name.");
            default -> GithubFailureException.rejected(status, reason(body));
        };
    }

    private static boolean rateLimited(HttpHeaders headers, int status) {
        return status == 429
                || "0".equals(headers.getFirst("x-ratelimit-remaining"))
                || headers.getFirst(HttpHeaders.RETRY_AFTER) != null;
    }

    private String reason(String body) {
        ErrorBody error;

        try {
            error = jsonMapper.readValue(body, ErrorBody.class);
        } catch (JacksonException notGithubsJson) {
            error = null;
        }

        if (error == null || StringUtils.isBlank(error.message())) {
            return "GitHub refused the request.";
        }

        Stream<String> details = error.errors() == null
                ? Stream.empty()
                : error.errors().stream().map(GithubErrorResponseFilter::detail).filter(Objects::nonNull);

        String reason = Stream.concat(Stream.of(error.message()), details)
                .collect(Collectors.joining("; "))
                .replaceAll("\\p{Cntrl}+", " ")
                .strip();

        return "GitHub said: " + StringUtils.appendIfMissing(StringUtils.abbreviate(reason, MAX_REASON_CHARACTERS), ".");
    }

    private static String detail(Object error) {
        if (!(error instanceof Map<?, ?> fields)) {
            return error == null ? null : error.toString();
        }

        if (fields.get("message") != null) {
            return fields.get("message").toString();
        }

        return fields.get("field") == null || fields.get("code") == null
                ? null
                : fields.get("field") + " " + fields.get("code");
    }
}
