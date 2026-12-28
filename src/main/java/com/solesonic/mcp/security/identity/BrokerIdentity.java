package com.solesonic.mcp.security.identity;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static com.solesonic.mcp.config.atlassian.AtlassianTokenBrokerClientConfig.ATLASSIAN_TOKEN_BROKER;

/**
 * Calls the token broker (llm-api) with the user's own identity rather than this server's service account
 * (agentic identity, Phase 4).
 * <p>
 * Before, the broker minted an Atlassian or Google token for whichever user id this server named. Now every
 * authenticated MCP request's bearer token (llm-api's on-behalf-of token for the user) is remembered for the user
 * until it expires; a broker call for that user exchanges it at Keycloak, as the broker client
 * ({@code solesonic-mcp-token-broker}), for a token with audience {@code token-broker} and the user as
 * {@code sub}, and sends that instead of the client-credentials token. llm-api then checks the user in the body is
 * the token's subject.
 * <p>
 * {@code solesonic.identity.broker}: {@code off} always uses the client-credentials token (as before);
 * {@code observe} uses the user's token when it can and falls back to client credentials; {@code enforce} refuses
 * a broker call it can't make as the user. Graph work that outlives the user's token (about five minutes) can't
 * reach the broker in enforce mode until the user's next request.
 */
@Component
public class BrokerIdentity {
    private static final Logger log = LoggerFactory.getLogger(BrokerIdentity.class);

    /**
     * The ClientRequest attribute a broker call names its user with.
     */
    public static final String BROKER_USER = BrokerIdentity.class.getName() + ".user";

    private static final String GRANT_TYPE = "urn:ietf:params:oauth:grant-type:token-exchange";
    private static final String ACCESS_TOKEN_TYPE = "urn:ietf:params:oauth:token-type:access_token";
    private static final long EXPIRY_MARGIN_SECONDS = 30;
    private static final int MAX_USERS = 5000;

    public enum Mode { OFF, OBSERVE, ENFORCE }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ExchangeResponse(@JsonProperty("access_token") @Nullable String accessToken,
                            @JsonProperty("expires_in") @Nullable Long expiresIn) {
        @Override
        public String toString() {
            return "ExchangeResponse[accessToken=<redacted>, expiresIn=" + expiresIn + "]";
        }
    }

    private record Held(String token, Instant expiresAt) {
        @Override
        public String toString() {
            return "Held[token=<redacted>, expiresAt=" + expiresAt + "]";
        }
    }

    private final Mode mode;
    private final String scope;
    private final Clock clock;
    private final WebClient keycloak;
    private final ClientRegistration brokerClient;
    private final Map<UUID, Held> callerTokens = new ConcurrentHashMap<>();
    private final Map<UUID, Held> brokerTokens = new ConcurrentHashMap<>();

    @Autowired
    public BrokerIdentity(@Value("${solesonic.identity.broker:off}") String mode,
                          @Value("${solesonic.identity.broker-scope:aud-token-broker}") String scope,
                          ClientRegistrationRepository clientRegistrationRepository) {
        this(Mode.valueOf(mode.trim().toUpperCase(Locale.ROOT)), scope, Clock.systemUTC(), WebClient.create(),
                clientRegistrationRepository.findByRegistrationId(ATLASSIAN_TOKEN_BROKER));
    }

    BrokerIdentity(Mode mode, String scope, Clock clock, WebClient keycloak, ClientRegistration brokerClient) {
        this.mode = mode;
        this.scope = scope;
        this.clock = clock;
        this.keycloak = keycloak;
        this.brokerClient = brokerClient;
        log.info("Agentic identity for broker calls: {}", mode);
    }

    public Mode mode() {
        return mode;
    }

    /**
     * Remembers the caller's bearer token for its user, until it expires.
     */
    public void remember(Jwt jwt) {
        if (mode == Mode.OFF || jwt.getSubject() == null || jwt.getExpiresAt() == null) {
            return;
        }

        UUID userId;
        try {
            userId = UUID.fromString(jwt.getSubject());
        } catch (IllegalArgumentException notAUser) {
            return;
        }

        if (callerTokens.size() >= MAX_USERS) {
            Instant now = clock.instant();
            callerTokens.values().removeIf(held -> !held.expiresAt().isAfter(now));
            brokerTokens.values().removeIf(held -> !held.expiresAt().isAfter(now));
        }

        callerTokens.put(userId, new Held(jwt.getTokenValue(), jwt.getExpiresAt()));
    }

    /**
     * Records each authenticated request's token; registered after bearer authentication.
     */
    public OncePerRequestFilter captureFilter() {
        return new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response,
                                            @NonNull FilterChain filterChain) throws ServletException, IOException {
                Authentication authentication = SecurityContextHolder.getContext().getAuthentication();

                if (authentication != null && authentication.getPrincipal() instanceof Jwt jwt) {
                    remember(jwt);
                }

                filterChain.doFilter(request, response);
            }
        };
    }

    /**
     * Added after the client-credentials filter on a broker WebClient: replaces its token with the user's
     * delegated one when the request names its user ({@link #BROKER_USER}).
     */
    public ExchangeFilterFunction filter() {
        return (request, next) -> {
            if (mode == Mode.OFF) {
                return next.exchange(request);
            }

            Optional<UUID> user = request.attribute(BROKER_USER).filter(UUID.class::isInstance).map(UUID.class::cast);

            if (user.isEmpty()) {
                return refuseOrPass(request, next, "no-user", null);
            }

            return delegatedToken(user.get())
                    .flatMap(token -> {
                        log.info("identity hop=broker result=delegated mode={} user={}", mode, user.get());
                        return next.exchange(ClientRequest.from(request)
                                .headers(headers -> headers.setBearerAuth(token))
                                .build());
                    })
                    .switchIfEmpty(Mono.defer(() -> refuseOrPass(request, next, "no-user-token", user.get())))
                    .onErrorResume(ExchangeFailed.class,
                            error -> refuseOrPass(request, next, "exchange-failed", user.get()));
        };
    }

    private Mono<ClientResponse> refuseOrPass(ClientRequest request, ExchangeFunction next, String result,
                                              @Nullable UUID user) {
        log.info("identity hop=broker result={} mode={} user={}", result, mode, user);

        if (mode == Mode.ENFORCE) {
            return Mono.error(new IllegalStateException("The broker can only be called as the user (" + result + ")"));
        }

        return next.exchange(request);
    }

    static final class ExchangeFailed extends RuntimeException {
        ExchangeFailed(String message, @Nullable Throwable cause) {
            super(message, cause);
        }
    }

    Mono<String> delegatedToken(UUID userId) {
        Instant now = clock.instant();
        Held cached = brokerTokens.get(userId);
        Held caller = callerTokens.get(userId);

        if (caller == null || !caller.expiresAt().isAfter(now)) {
            return Mono.empty();
        }

        if (cached != null && cached.expiresAt().minusSeconds(EXPIRY_MARGIN_SECONDS).isAfter(now)) {
            return Mono.just(cached.token());
        }

        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", GRANT_TYPE);
        form.add("client_id", brokerClient.getClientId());
        form.add("client_secret", brokerClient.getClientSecret());
        form.add("subject_token", caller.token());
        form.add("subject_token_type", ACCESS_TOKEN_TYPE);
        form.add("requested_token_type", ACCESS_TOKEN_TYPE);
        form.add("scope", scope);

        return keycloak.post()
                .uri(brokerClient.getProviderDetails().getTokenUri())
                .body(BodyInserters.fromFormData(form))
                .retrieve()
                .bodyToMono(ExchangeResponse.class)
                .onErrorMap(error -> !(error instanceof ExchangeFailed),
                        error -> new ExchangeFailed("token exchange failed: " + error.getMessage(), error))
                .flatMap(response -> response.accessToken() == null
                        ? Mono.<ExchangeResponse>error(new ExchangeFailed("token exchange returned no access_token", null))
                        : Mono.just(response))
                .map(response -> {
                    Instant expiresAt = clock.instant().plusSeconds(response.expiresIn() == null ? 60 : response.expiresIn());
                    brokerTokens.put(userId, new Held(response.accessToken(), expiresAt));
                    return response.accessToken();
                });
    }
}
