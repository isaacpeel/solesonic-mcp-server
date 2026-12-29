package com.solesonic.mcp.config.github;

import com.solesonic.mcp.security.identity.BrokerIdentity;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.http.codec.json.JacksonJsonDecoder;
import org.springframework.http.codec.json.JacksonJsonEncoder;
import org.springframework.security.oauth2.client.ReactiveOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.web.reactive.function.client.ServerOAuth2AuthorizedClientExchangeFilterFunction;
import org.springframework.web.reactive.function.client.WebClient;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static com.solesonic.mcp.config.atlassian.AtlassianTokenBrokerClientConfig.ATLASSIAN_TOKEN_BROKER;
import static com.solesonic.mcp.config.github.GithubConstants.GITHUB_TOKEN_BROKER_WEB_CLIENT;

/**
 * The client that asks solesonic-llm-api for a user's GitHub token. It shares the Atlassian client registration, as
 * the Google one does (see {@code GoogleTokenBrokerClientConfig}).
 */
@Configuration
public class GithubTokenBrokerClientConfig {

    @Value("${github.token.broker.uri}")
    private String githubTokenBrokerUri;

    @Bean
    @Qualifier(GITHUB_TOKEN_BROKER_WEB_CLIENT)
    public WebClient githubTokenBrokerWebClient(JsonMapper jsonMapper,
                                                ReactiveOAuth2AuthorizedClientManager authorizedClientManager,
                                                BrokerIdentity brokerIdentity) {
        ServerOAuth2AuthorizedClientExchangeFilterFunction oauth2Client =
                new ServerOAuth2AuthorizedClientExchangeFilterFunction(authorizedClientManager);
        oauth2Client.setDefaultClientRegistrationId(ATLASSIAN_TOKEN_BROKER);

        return WebClient.builder()
                .baseUrl(githubTokenBrokerUri)
                .defaultHeaders(httpHeaders -> {
                    httpHeaders.setContentType(MediaType.APPLICATION_JSON);
                    httpHeaders.setAccept(List.of(MediaType.APPLICATION_JSON));
                })
                .codecs(configurer -> {
                    configurer.defaultCodecs().jacksonJsonEncoder(new JacksonJsonEncoder(jsonMapper));
                    configurer.defaultCodecs().jacksonJsonDecoder(new JacksonJsonDecoder(jsonMapper));
                })
                .filter(oauth2Client)
                //Runs after the client-credentials filter: swaps in the user's delegated token (agentic identity).
                .filter(brokerIdentity.filter())
                .build();
    }
}
