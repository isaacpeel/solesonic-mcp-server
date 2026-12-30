package com.solesonic.mcp.service.woodpecker;

import com.solesonic.mcp.config.JacksonConfig;
import com.solesonic.mcp.config.woodpecker.WoodpeckerClientConfig;
import com.solesonic.service.woodpecker.WoodpeckerClient;
import com.solesonic.service.woodpecker.WoodpeckerPipelineCatalog;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.codec.json.JacksonJsonEncoder;
import org.springframework.mock.http.client.reactive.MockClientHttpRequest;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeStrategies;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** Woodpecker's API as canned answers, behind the real web client configuration. */
class FakeWoodpecker {
    static final String TOKEN = "secret-token";
    static final String URL = "https://ci.test";
    static final String LOOKUP = "GET /api/repos/lookup/isaacpeel/";
    static final String AGENT_RUNS = "GET /api/repos/1/pipelines?event=manual&perPage=50";
    static final String API_RUNS = "GET /api/repos/7/pipelines?event=manual&perPage=50";
    static final String WORKFLOWS = "GET /api/repos/1/workflows?branch=main";

    final Map<String, Supplier<Mono<ClientResponse>>> routes = new ConcurrentHashMap<>();
    final List<String> requests = Collections.synchronizedList(new ArrayList<>());
    final Map<String, String> bodies = new ConcurrentHashMap<>();
    final JsonMapper jsonMapper = new JacksonConfig().jsonMapper();

    FakeWoodpecker() {
        json(LOOKUP + "solesonic-agents", "{\"id\":1,\"name\":\"solesonic-agents\"}");
        json(LOOKUP + "solesonic-llm-api", "{\"id\":7,\"name\":\"solesonic-llm-api\",\"default_branch\":\"main\"}");
        json(LOOKUP + "lexa-bot", "{\"id\":9,\"name\":\"lexa-bot\"}");
        json(WORKFLOWS, "[{\"name\":\"log-agent\"},{\"name\":\"nba-agent\"},{\"name\":\"tv-agent\"}]");
        branches(1, "main", "old-idea");
        branches(7, "main", "2.0.0", "2.1.0", "2.1.0-draft");
        branches(9, "main");
        json(AGENT_RUNS, "[]");
        json(API_RUNS, "[]");
    }

    static String branchesOf(long repository) {
        return "GET /api/repos/" + repository + "/branches?page=1&perPage=50";
    }

    void branches(long repository, String... names) {
        json(branchesOf(repository), jsonMapper.writeValueAsString(names));
    }

    void json(String request, String body) {
        status(request, 200, body);
    }

    void status(String request, int status, String body) {
        routes.put(request, () -> Mono.just(ClientResponse.create(HttpStatusCode.valueOf(status),
                        ExchangeStrategies.withDefaults())
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .body(body).build()));
    }

    void fails(String request, Throwable failure) {
        routes.put(request, () -> Mono.error(new WebClientRequestException(failure, HttpMethod.GET, URI.create(URL), new HttpHeaders())));
    }

    long count(String request) {
        return requests.stream().filter(request::equals).count();
    }

    long starts() {
        return requests.stream().filter(request -> request.startsWith("POST")).count();
    }

    WoodpeckerClient client(Duration limit) {
        return new WoodpeckerClient(new WoodpeckerClientConfig(URL, TOKEN).clientBuilder(jsonMapper)
                .exchangeFunction(this::answer).build(), limit, limit);
    }

    WoodpeckerPipelineCatalog catalog(WoodpeckerClient client, Clock clock) {
        return new WoodpeckerPipelineCatalog(client, "isaacpeel", "solesonic-agents",
                List.of("solesonic-agents", "solesonic-llm-api", "lexa-bot"), clock);
    }

    private Mono<ClientResponse> answer(ClientRequest request) {
        String query = request.url().getRawQuery();
        String key = request.method() + " " + request.url().getRawPath() + (query == null ? "" : "?" + query);
        requests.add(key);

        if (request.method() == HttpMethod.POST) {
            MockClientHttpRequest written = new MockClientHttpRequest(request.method(), request.url());
            request.writeTo(written, ExchangeStrategies.builder()
                    .codecs(codecs -> codecs.defaultCodecs().jacksonJsonEncoder(new JacksonJsonEncoder(jsonMapper)))
                    .build()).block();
            bodies.put(key, written.getBodyAsString().defaultIfEmpty("").block());
        }

        Supplier<Mono<ClientResponse>> route = routes.get(key);
        return route == null ? Mono.error(new AssertionError("Unexpected request: " + key)) : route.get();
    }
}
