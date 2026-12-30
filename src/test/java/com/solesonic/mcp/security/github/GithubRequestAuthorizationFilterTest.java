package com.solesonic.mcp.security.github;

import com.solesonic.mcp.exception.github.GithubFailureException;
import com.solesonic.mcp.security.identity.CallerIdentity;
import com.solesonic.service.github.GithubTokenBrokerService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;

class GithubRequestAuthorizationFilterTest {

    private static final CallerIdentity CALLER = new CallerIdentity(UUID.randomUUID());
    private static final URI MERGE = URI.create("https://api.github.test/repos/octo/app/pulls/12/merge");

    private final GithubTokenBrokerService broker = mock(GithubTokenBrokerService.class);
    private final GithubRequestAuthorizationFilter filter = new GithubRequestAuthorizationFilter(broker);
    private final Deque<HttpStatus> answers = new ArrayDeque<>();
    private final List<String> sentTokens = new ArrayList<>();
    private final GithubWriteAttempt attempt = new GithubWriteAttempt();

    private Mono<ClientResponse> exchange(ClientRequest request) {
        sentTokens.add(request.headers().getFirst(AUTHORIZATION));
        return Mono.just(ClientResponse.create(answers.remove()).build());
    }

    private HttpStatus filtered() {
        ClientRequest request = ClientRequest.create(HttpMethod.PUT, MERGE)
                .attributes(CALLER.requestAttributes())
                .attribute(GithubWriteAttempt.REQUEST_ATTRIBUTE, attempt)
                .build();

        return HttpStatus.valueOf(filter.filter(request, this::exchange).block().statusCode().value());
    }

    @Test
    void attachesTheCallersToken() {
        when(broker.accessToken(CALLER.userId())).thenReturn(Mono.just("one"));
        answers.add(HttpStatus.OK);

        assertEquals(HttpStatus.OK, filtered());
        assertEquals(List.of("Bearer one"), sentTokens);
        assertFalse(attempt.abandon());
    }

    @Test
    void aRequestWithoutACaller_isNotSent() {
        Mono<ClientResponse> response = filter.filter(ClientRequest.create(HttpMethod.GET, MERGE).build(), this::exchange);

        assertThrows(IllegalStateException.class, response::block);
        assertTrue(sentTokens.isEmpty());
        verifyNoInteractions(broker);
    }

    @Test
    void afterA401_asksTheBrokerAgain_andRepeatsOnce() {
        when(broker.accessToken(CALLER.userId())).thenReturn(Mono.just("old"), Mono.just("new"));
        answers.addAll(List.of(HttpStatus.UNAUTHORIZED, HttpStatus.OK));

        assertEquals(HttpStatus.OK, filtered());
        assertEquals(List.of("Bearer old", "Bearer new"), sentTokens);
    }

    @Test
    void aSecond401_isPassedOn() {
        when(broker.accessToken(CALLER.userId())).thenReturn(Mono.just("old"), Mono.just("new"));
        answers.addAll(List.of(HttpStatus.UNAUTHORIZED, HttpStatus.UNAUTHORIZED));

        assertEquals(HttpStatus.UNAUTHORIZED, filtered());
        assertEquals(2, sentTokens.size());
    }

    @Test
    void aWriteAlreadyGivenUp_isNotSent() {
        when(broker.accessToken(CALLER.userId())).thenReturn(Mono.just("one"));
        assertTrue(attempt.abandon());

        assertThrows(GithubFailureException.class, this::filtered);
        assertTrue(sentTokens.isEmpty());
    }
}
