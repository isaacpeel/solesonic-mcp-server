package com.solesonic.mcp.config.tavily;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TavilyBackupKeyFilterTest {

    private final List<String> keys = new ArrayList<>();

    private String search(int firstStatus, String backupKey) {
        return WebClient.builder()
                .baseUrl("https://tavily.test")
                .defaultHeaders(httpHeaders -> httpHeaders.setBearerAuth("first"))
                .filter(new TavilyBackupKeyFilter(backupKey))
                .exchangeFunction(request -> {
                    keys.add(request.headers().getFirst(HttpHeaders.AUTHORIZATION));
                    HttpStatusCode status = HttpStatusCode.valueOf(keys.size() == 1 ? firstStatus : 200);
                    return Mono.just(ClientResponse.create(status).body("results").build());
                })
                .build()
                .post().uri("/search").bodyValue("query").retrieve().bodyToMono(String.class).block();
    }

    @Test
    void theBackupKeyIsUsedWhenThePlanLimitIsReached() {
        assertEquals("results", search(432, "backup"));
        assertEquals(List.of("Bearer first", "Bearer backup"), keys);
    }

    @Test
    void withoutABackupKeyTheErrorStands() {
        assertThrows(WebClientResponseException.class, () -> search(432, ""));
        assertEquals(List.of("Bearer first"), keys);
    }

    @Test
    void anotherErrorDoesNotUseTheBackupKey() {
        assertThrows(WebClientResponseException.class, () -> search(429, "backup"));
        assertEquals(List.of("Bearer first"), keys);
    }
}
