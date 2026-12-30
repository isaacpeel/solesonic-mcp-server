package com.solesonic.mcp.config.woodpecker;

import com.solesonic.mcp.config.JacksonConfig;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import reactor.core.publisher.Mono;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WoodpeckerClientConfigTest {

    @Test
    void theAddressAndTheTokenComeFromTheProperties() {
        AtomicReference<ClientRequest> sent = new AtomicReference<>();

        new WoodpeckerClientConfig("https://ci.test", "my-token").clientBuilder(new JacksonConfig().jsonMapper())
                .exchangeFunction(request -> {
                    sent.set(request);
                    return Mono.just(ClientResponse.create(HttpStatus.OK).build());
                })
                .build().get().uri("/api/repos/1").retrieve().toBodilessEntity().block();

        assertEquals("https://ci.test/api/repos/1", sent.get().url().toString());
        assertEquals("Bearer my-token", sent.get().headers().getFirst(HttpHeaders.AUTHORIZATION));
    }
}
