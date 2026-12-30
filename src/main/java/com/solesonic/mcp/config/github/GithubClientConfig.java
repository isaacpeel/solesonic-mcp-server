package com.solesonic.mcp.config.github;

import com.solesonic.mcp.security.github.GithubRequestAuthorizationFilter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.http.codec.json.JacksonJsonDecoder;
import org.springframework.http.codec.json.JacksonJsonEncoder;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;
import reactor.netty.resources.ConnectionProvider;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;

import static com.solesonic.mcp.config.github.GithubConstants.GITHUB_API_WEB_CLIENT;

@Configuration
public class GithubClientConfig {
    //Idle connections are dropped before GitHub closes them, as in AtlassianClientConfig.
    static final Duration MAX_IDLE = Duration.ofSeconds(20);
    static final Duration MAX_LIFE = Duration.ofMinutes(5);

    /** A page of 100 pull requests or releases passes the 256 KB default. */
    static final int MAX_RESPONSE_BYTES = 10 * 1024 * 1024;

    private final String githubApiUri;
    private final GithubRequestAuthorizationFilter githubRequestAuthorizationFilter;
    private final GithubErrorResponseFilter githubErrorResponseFilter;

    public GithubClientConfig(@Value("${github.api.uri}") String githubApiUri,
                              GithubRequestAuthorizationFilter githubRequestAuthorizationFilter,
                              GithubErrorResponseFilter githubErrorResponseFilter) {
        this.githubApiUri = githubApiUri;
        this.githubRequestAuthorizationFilter = githubRequestAuthorizationFilter;
        this.githubErrorResponseFilter = githubErrorResponseFilter;
    }

    @Bean
    @Qualifier(GITHUB_API_WEB_CLIENT)
    public WebClient githubApiWebClient(JsonMapper jsonMapper) {
        ConnectionProvider pool = ConnectionProvider.builder("github-api")
                .maxIdleTime(MAX_IDLE)
                .maxLifeTime(MAX_LIFE)
                .evictInBackground(MAX_IDLE)
                .build();

        return clientBuilder(jsonMapper)
                .clientConnector(new ReactorClientHttpConnector(HttpClient.create(pool)))
                .build();
    }

    /**
     * Everything but the connection. The error filter is outermost, so the authorization filter sees GitHub's own
     * {@code 401} and can repeat the request with a new token.
     */
    public WebClient.Builder clientBuilder(JsonMapper jsonMapper) {
        return WebClient.builder()
                .baseUrl(githubApiUri)
                .defaultHeaders(httpHeaders -> {
                    httpHeaders.setContentType(MediaType.APPLICATION_JSON);
                    httpHeaders.setAccept(List.of(MediaType.valueOf("application/vnd.github+json")));
                    httpHeaders.set("X-GitHub-Api-Version", "2026-03-10");
                })
                .codecs(configurer -> {
                    configurer.defaultCodecs().maxInMemorySize(MAX_RESPONSE_BYTES);
                    configurer.defaultCodecs().jacksonJsonEncoder(new JacksonJsonEncoder(jsonMapper));
                    configurer.defaultCodecs().jacksonJsonDecoder(new JacksonJsonDecoder(jsonMapper));
                })
                .filter(githubErrorResponseFilter)
                .filter(githubRequestAuthorizationFilter)
                .filter(new GithubReadRetry());
    }
}
