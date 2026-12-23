package com.solesonic.mcp.config.atlassian;

import com.solesonic.mcp.security.atlassian.AtlassianRequestAuthorizationFilter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import reactor.netty.http.client.HttpClient;
import reactor.netty.resources.ConnectionProvider;
import org.springframework.http.codec.json.JacksonJsonDecoder;
import org.springframework.http.codec.json.JacksonJsonEncoder;
import org.springframework.web.reactive.function.client.WebClient;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;

import static com.solesonic.mcp.config.atlassian.AtlassianConstants.ATLASSIAN_API_WEB_CLIENT;

@Configuration
public class AtlassianClientConfig {
    /*
     * Atlassian closes idle connections; a pooled one reused after that fails with "Connection reset by peer". Idle
     * connections are dropped here first, and a read that still hits one is retried once (AtlassianConnectionRetry).
     */
    static final Duration MAX_IDLE = Duration.ofSeconds(20);
    static final Duration MAX_LIFE = Duration.ofMinutes(5);

    /** An issue lists all its attachments, which can pass the 256 KB default. */
    static final int MAX_RESPONSE_BYTES = 10 * 1024 * 1024;

    @Value("${jira.api.uri}")
    private String atlassianApiUri;

    private final AtlassianRequestAuthorizationFilter atlassianRequestAuthorizationFilter;
    private final AtlassianErrorResponseFilter atlassianErrorResponseFilter;

    public AtlassianClientConfig(AtlassianRequestAuthorizationFilter atlassianRequestAuthorizationFilter,
                                 AtlassianErrorResponseFilter atlassianErrorResponseFilter) {
        this.atlassianRequestAuthorizationFilter = atlassianRequestAuthorizationFilter;
        this.atlassianErrorResponseFilter = atlassianErrorResponseFilter;
    }

    @Bean
    @Qualifier(ATLASSIAN_API_WEB_CLIENT)
    public WebClient atlassianApiWebClient(JsonMapper jsonMapper) {

        ConnectionProvider pool = ConnectionProvider.builder("atlassian-api")
                .maxIdleTime(MAX_IDLE)
                .maxLifeTime(MAX_LIFE)
                .evictInBackground(MAX_IDLE)
                .build();

        return WebClient.builder()
                .clientConnector(new ReactorClientHttpConnector(HttpClient.create(pool)))
                .baseUrl(atlassianApiUri)
                .defaultHeaders(httpHeaders -> {
                    httpHeaders.setContentType(MediaType.APPLICATION_JSON);
                    httpHeaders.setAccept(List.of(MediaType.APPLICATION_JSON));
                })
                .codecs(configurer -> {
                    configurer.defaultCodecs().maxInMemorySize(MAX_RESPONSE_BYTES);
                    configurer.defaultCodecs().jacksonJsonEncoder(new JacksonJsonEncoder(jsonMapper));
                    configurer.defaultCodecs().jacksonJsonDecoder(new JacksonJsonDecoder(jsonMapper));

                })
                .filter(atlassianRequestAuthorizationFilter)
                .filter(atlassianErrorResponseFilter)
                .filter(new AtlassianConnectionRetry())
                .build();
    }
}
