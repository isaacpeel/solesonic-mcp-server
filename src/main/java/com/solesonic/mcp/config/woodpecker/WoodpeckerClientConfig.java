package com.solesonic.mcp.config.woodpecker;

import com.solesonic.mcp.exception.woodpecker.WoodpeckerFailureException;
import io.netty.channel.ChannelOption;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.http.codec.json.JacksonJsonDecoder;
import org.springframework.http.codec.json.JacksonJsonEncoder;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;
import reactor.netty.resources.ConnectionProvider;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;

/** The client for Woodpecker's API. It signs in with one shared token, which has all the rights of its Woodpecker user. */
@Configuration
public class WoodpeckerClientConfig {
    private static final Logger log = LoggerFactory.getLogger(WoodpeckerClientConfig.class);

    public static final String WOODPECKER_WEB_CLIENT = "woodpeckerWebClient";

    //As in GithubClientConfig.
    private static final Duration MAX_IDLE = Duration.ofSeconds(20);
    private static final Duration MAX_LIFE = Duration.ofMinutes(5);
    private static final int CONNECT_TIMEOUT_MILLIS = 5_000;

    /** 50 runs pass the 256 KB default. */
    private static final int MAX_RESPONSE_BYTES = 10 * 1024 * 1024;

    private final String uri;
    private final String token;

    public WoodpeckerClientConfig(@Value("${woodpecker.api.uri}") String uri,
                                  @Value("${woodpecker.api.token}") String token) {
        this.uri = uri;
        this.token = token;
    }

    @Bean
    @Qualifier(WOODPECKER_WEB_CLIENT)
    public WebClient woodpeckerWebClient(JsonMapper jsonMapper) {
        ConnectionProvider pool = ConnectionProvider.builder("woodpecker-api")
                .maxIdleTime(MAX_IDLE)
                .maxLifeTime(MAX_LIFE)
                .evictInBackground(MAX_IDLE)
                .build();

        //Netty's own retry is off: it would also repeat a start. WoodpeckerClient retries the reads.
        HttpClient httpClient = HttpClient.create(pool)
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, CONNECT_TIMEOUT_MILLIS)
                .disableRetry(true);

        return clientBuilder(jsonMapper)
                .clientConnector(new ReactorClientHttpConnector(httpClient))
                .build();
    }

    /** Everything but the connection. */
    public WebClient.Builder clientBuilder(JsonMapper jsonMapper) {
        return WebClient.builder()
                .baseUrl(uri)
                .defaultHeaders(httpHeaders -> {
                    httpHeaders.setBearerAuth(token);
                    httpHeaders.setContentType(MediaType.APPLICATION_JSON);
                    httpHeaders.setAccept(List.of(MediaType.APPLICATION_JSON));
                })
                .codecs(configurer -> {
                    configurer.defaultCodecs().maxInMemorySize(MAX_RESPONSE_BYTES);
                    configurer.defaultCodecs().jacksonJsonEncoder(new JacksonJsonEncoder(jsonMapper));
                    configurer.defaultCodecs().jacksonJsonDecoder(new JacksonJsonDecoder(jsonMapper));
                })
                .filter(WoodpeckerClientConfig::failOnErrorStatus);
    }

    /** Woodpecker's own error text isn't fit to show: a missing branch, for one, is a bare {@code 500}. */
    private static Mono<ClientResponse> failOnErrorStatus(ClientRequest request, ExchangeFunction next) {
        return next.exchange(request).flatMap(response -> {
            if (response.statusCode().is2xxSuccessful()) {
                return Mono.just(response);
            }

            int status = response.statusCode().value();
            log.warn("Woodpecker answered {} to {} {}", status, request.method(), request.url().getPath());

            return response.releaseBody().then(Mono.error(failure(request.method(), status)));
        });
    }

    private static WoodpeckerFailureException failure(HttpMethod method, int status) {
        if (status == 401 || status == 403) {
            return WoodpeckerFailureException.accessRefused();
        }

        return HttpMethod.GET.equals(method) || status < 500
                ? WoodpeckerFailureException.answered(String.valueOf(status))
                : WoodpeckerFailureException.notConfirmed();
    }
}
