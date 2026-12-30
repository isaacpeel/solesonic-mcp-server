package com.solesonic.service.github;

import com.solesonic.mcp.exception.github.GithubFailureException;
import com.solesonic.mcp.security.identity.BrokerIdentity;
import com.solesonic.model.github.auth.GithubTokenExchange;
import com.solesonic.model.github.auth.GithubTokenResponse;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.codec.DecodingException;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.util.UUID;

import static com.solesonic.mcp.config.github.GithubConstants.GITHUB_TOKEN_BROKER_WEB_CLIENT;

/**
 * Asks solesonic-llm-api for a user's GitHub access token. Nothing is cached, so disconnecting, or connecting another
 * GitHub account, takes effect on the next request. The refresh token never reaches this application.
 */
@Service
public class GithubTokenBrokerService {
    private static final Logger log = LoggerFactory.getLogger(GithubTokenBrokerService.class);

    private static final String RECONNECT_REQUIRED = "RECONNECT_REQUIRED";
    private static final String RATE_LIMITED = "RATE_LIMITED";

    private record BrokerError(String code) {
    }

    private final WebClient tokenBrokerWebClient;
    private final JsonMapper jsonMapper;

    public GithubTokenBrokerService(@Qualifier(GITHUB_TOKEN_BROKER_WEB_CLIENT) WebClient tokenBrokerWebClient,
                                    JsonMapper jsonMapper) {
        this.tokenBrokerWebClient = tokenBrokerWebClient;
        this.jsonMapper = jsonMapper;
    }

    public Mono<String> accessToken(UUID userId) {
        return tokenBrokerWebClient.post()
                .attribute(BrokerIdentity.BROKER_USER, userId)
                .bodyValue(new GithubTokenExchange(userId))
                .exchangeToMono(response -> {
                    if (response.statusCode().isError()) {
                        return response.bodyToMono(String.class)
                                .defaultIfEmpty("")
                                .flatMap(body -> Mono.error(failure(userId, response.statusCode(), body)));
                    }

                    return response.bodyToMono(GithubTokenResponse.class);
                })
                .onErrorMap(DecodingException.class, _ -> {
                    //Its cause may quote the answer, which holds the token, so it isn't logged or passed on.
                    log.error("The GitHub token broker's answer for user {} was unreadable", userId);
                    return GithubFailureException.unavailable();
                })
                .mapNotNull(GithubTokenResponse::accessToken)
                .filter(StringUtils::isNotBlank)
                .switchIfEmpty(Mono.error(() -> {
                    log.error("The GitHub token broker returned no access token for user {}", userId);
                    return GithubFailureException.unavailable();
                }));
    }

    private GithubFailureException failure(UUID userId, HttpStatusCode status, String body) {
        String code = code(body);
        log.warn("The GitHub token broker answered {} ({}) for user {}", status.value(), code, userId);

        if (RECONNECT_REQUIRED.equals(code)) {
            return GithubFailureException.notConnected();
        }

        return RATE_LIMITED.equals(code) ? GithubFailureException.rateLimited() : GithubFailureException.unavailable();
    }

    /** Null when the answer isn't the broker's own, such as a gateway's error page. */
    private String code(String body) {
        try {
            BrokerError error = jsonMapper.readValue(body, BrokerError.class);
            return error == null ? null : error.code();
        } catch (JacksonException notTheBrokersJson) {
            return null;
        }
    }
}
