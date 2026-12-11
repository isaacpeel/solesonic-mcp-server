package com.solesonic.mcp.security.identity;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BrokerIdentityTest {
    private static final UUID USER = UUID.fromString("11111111-2222-3333-4444-555555555555");
    private static final Instant NOW = Instant.parse("2026-12-11T18:00:00Z");

    private final AtomicInteger exchanges = new AtomicInteger();
    private final List<String> sentAuthorization = new ArrayList<>();

    private final WebClient keycloak = WebClient.builder().exchangeFunction(request -> {
        exchanges.incrementAndGet();
        return Mono.just(ClientResponse.create(HttpStatus.OK)
                .header(HttpHeaders.CONTENT_TYPE, "application/json")
                .body("{\"access_token\":\"delegated-token\",\"expires_in\":300}")
                .build());
    }).build();

    private final ExchangeFunction broker = request -> {
        sentAuthorization.add(request.headers().getFirst(HttpHeaders.AUTHORIZATION));
        return Mono.just(ClientResponse.create(HttpStatus.OK).build());
    };

    private BrokerIdentity identity(BrokerIdentity.Mode mode) {
        ClientRegistration registration = ClientRegistration.withRegistrationId("atlassian-token-broker")
                .clientId("solesonic-mcp-token-broker").clientSecret("secret")
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .tokenUri("https://auth.test/realms/r/protocol/openid-connect/token").build();
        return new BrokerIdentity(mode, "aud-token-broker", Clock.fixed(NOW, ZoneOffset.UTC), keycloak, registration);
    }

    private static ClientRequest brokerCall(UUID user) {
        ClientRequest.Builder builder = ClientRequest.create(HttpMethod.POST, URI.create("https://api.test/broker/atlassian/token"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer service-account-token");
        if (user != null) {
            builder.attribute(BrokerIdentity.BROKER_USER, user);
        }
        return builder.build();
    }

    private static Jwt callerToken() {
        return Jwt.withTokenValue("user-obo-token").header("alg", "ES256").subject(USER.toString())
                .issuedAt(NOW.minusSeconds(10)).expiresAt(NOW.plusSeconds(290)).build();
    }

    @Test
    void offKeepsTheServiceAccount() {
        BrokerIdentity off = identity(BrokerIdentity.Mode.OFF);
        off.remember(callerToken());

        off.filter().filter(brokerCall(USER), broker).block();

        assertThat(sentAuthorization).containsExactly("Bearer service-account-token");
        assertThat(exchanges).hasValue(0);
    }

    @Test
    void sendsTheUsersDelegatedTokenAndCachesIt() {
        BrokerIdentity enforce = identity(BrokerIdentity.Mode.ENFORCE);
        enforce.remember(callerToken());

        enforce.filter().filter(brokerCall(USER), broker).block();
        enforce.filter().filter(brokerCall(USER), broker).block();

        assertThat(sentAuthorization).containsExactly("Bearer delegated-token", "Bearer delegated-token");
        assertThat(exchanges).hasValue(1);
    }

    @Test
    void observeFallsBackToTheServiceAccountWhenTheUserIsUnknown() {
        BrokerIdentity observe = identity(BrokerIdentity.Mode.OBSERVE);

        observe.filter().filter(brokerCall(USER), broker).block();

        assertThat(sentAuthorization).containsExactly("Bearer service-account-token");
    }

    @Test
    void enforceRefusesACallItCantMakeAsTheUser() {
        BrokerIdentity enforce = identity(BrokerIdentity.Mode.ENFORCE);

        assertThatThrownBy(() -> enforce.filter().filter(brokerCall(USER), broker).block())
                .hasMessageContaining("no-user-token");
        assertThatThrownBy(() -> enforce.filter().filter(brokerCall(null), broker).block())
                .hasMessageContaining("no-user");
        assertThat(sentAuthorization).isEmpty();
    }
}
