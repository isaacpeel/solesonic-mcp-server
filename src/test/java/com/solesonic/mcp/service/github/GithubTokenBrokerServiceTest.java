package com.solesonic.mcp.service.github;

import com.solesonic.mcp.config.JacksonConfig;
import com.solesonic.mcp.exception.github.GithubFailureException;
import com.solesonic.mcp.exception.github.GithubFailureException.Outcome;
import com.solesonic.mcp.security.identity.BrokerIdentity;
import com.solesonic.model.github.auth.GithubTokenResponse;
import com.solesonic.service.github.GithubTokenBrokerService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GithubTokenBrokerServiceTest {

    private static final UUID USER_ID = UUID.fromString("11111111-2222-3333-4444-555555555555");

    private final Deque<ClientResponse> answers = new ArrayDeque<>();
    private final List<ClientRequest> requests = new ArrayList<>();
    private final GithubTokenBrokerService service = new GithubTokenBrokerService(
            WebClient.builder()
                    .baseUrl("https://broker.example.com/broker/github/token")
                    .exchangeFunction(request -> {
                        requests.add(request);
                        return Mono.just(answers.removeFirst());
                    })
                    .build(),
            new JacksonConfig().jsonMapper());

    private void answer(HttpStatus status, String body) {
        answers.add(ClientResponse.create(status)
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .body(body)
                .build());
    }

    private void token(String token) {
        answer(HttpStatus.OK, """
                {"accessToken":"%s","expiresInSeconds":3600,"issuedAt":"2026-12-29T10:00:00Z","userId":"%s"}
                """.formatted(token, USER_ID));
    }

    private GithubFailureException failure() {
        return assertThrows(GithubFailureException.class, () -> service.accessToken(USER_ID).block());
    }

    @Test
    void asksTheBrokerEveryTime_asTheUser() {
        token("gho_one");
        token("gho_two");

        assertEquals("gho_one", service.accessToken(USER_ID).block());
        assertEquals("gho_two", service.accessToken(USER_ID).block());
        assertEquals(2, requests.size());
        assertEquals(USER_ID, requests.getFirst().attribute(BrokerIdentity.BROKER_USER).orElseThrow());
    }

    @Test
    void reconnectRequired_meansNotConnected() {
        answer(HttpStatus.BAD_REQUEST, "{\"code\":\"RECONNECT_REQUIRED\",\"message\":\"gone\"}");

        GithubFailureException failure = failure();

        assertTrue(failure.getMessage().startsWith("Your GitHub account isn't connected."));
        assertEquals(Outcome.DENIED, failure.outcome());
    }

    @Test
    void rateLimited() {
        answer(HttpStatus.TOO_MANY_REQUESTS, "{\"code\":\"RATE_LIMITED\",\"message\":\"slow down\"}");

        assertEquals("GitHub is limiting requests. Try again later.", failure().getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"code\":\"UPSTREAM_UNAVAILABLE\"}", "<html>502 Bad Gateway</html>", "", "null", "[]"})
    void anyOtherFailure_isNotAReconnect(String body) {
        answer(HttpStatus.BAD_REQUEST, body);

        assertTrue(failure().getMessage().startsWith("GitHub is unavailable right now."));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"accessToken\":null}", "{\"accessToken\":\" \"}", ""})
    void anAnswerWithoutAToken_isAFailure(String body) {
        answer(HttpStatus.OK, body);

        assertTrue(failure().getMessage().startsWith("GitHub is unavailable right now."));
    }

    @Test
    void theTokenIsNotPrinted() {
        assertFalse(new GithubTokenResponse("gho_secret").toString().contains("gho_secret"));
    }
}
