package com.solesonic.mcp.config.atlassian;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.net.URI;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AtlassianConnectionRetryTest {

    private static final String BASE = "https://api.atlassian.com/ex/jira/cloud/rest/api/3";

    private static ClientRequest request(HttpMethod method, String path) {
        return ClientRequest.create(method, URI.create(BASE + path)).build();
    }

    /** Fails the first exchange with a connection reset, then answers 200. */
    private static ExchangeFunction resetOnce(AtomicInteger calls) {
        return request -> calls.incrementAndGet() == 1
                ? Mono.error(new WebClientRequestException(new IOException("Connection reset by peer"),
                request.method(), request.url(), request.headers()))
                : Mono.just(ClientResponse.create(HttpStatus.OK).build());
    }

    @Test
    void aSearchHitByAConnectionResetIsRetriedOnce() {
        AtomicInteger calls = new AtomicInteger();

        ClientResponse response = new AtlassianConnectionRetry()
                .filter(request(HttpMethod.POST, "/search/jql"), resetOnce(calls)).block();

        assertNotNull(response);
        assertEquals(HttpStatus.OK, response.statusCode());
        assertEquals(2, calls.get());
    }

    @Test
    void aWriteIsNeverRetried() {
        AtomicInteger calls = new AtomicInteger();

        assertThrows(WebClientRequestException.class, () -> new AtlassianConnectionRetry()
                .filter(request(HttpMethod.POST, "/issue"), resetOnce(calls)).block());
        assertEquals(1, calls.get());
    }

    @Test
    void readsAreGetsAndTheSearchPosts() {
        assertTrue(AtlassianConnectionRetry.isRead(request(HttpMethod.GET, "/issue/IB-1")));
        assertTrue(AtlassianConnectionRetry.isRead(request(HttpMethod.POST, "/search/approximate-count")));
        assertFalse(AtlassianConnectionRetry.isRead(request(HttpMethod.PUT, "/issue/IB-1/assignee")));
        assertFalse(AtlassianConnectionRetry.connectionFailure(new IllegalStateException("not a connection problem")));
    }
}
