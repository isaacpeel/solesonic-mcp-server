package com.solesonic.mcp.config.atlassian;

import com.solesonic.mcp.security.identity.BrokerIdentity;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.codec.json.JacksonJsonDecoder;
import org.springframework.util.unit.DataSize;
import org.springframework.web.reactive.function.client.WebClient;
import tools.jackson.databind.json.JsonMapper;

import static com.solesonic.mcp.config.atlassian.AtlassianConstants.CHAT_ATTACHMENT_WEB_CLIENT;

/**
 * The client that reads a user's own chat attachments from llm-api, to send them to Jira.
 * <p>
 * Only ever called as the user, with the delegated token {@link BrokerIdentity} exchanges: there is no
 * client-credentials filter to fall back to, and llm-api accepts nothing else. With
 * {@code solesonic.identity.broker=off} no such token exists, so attaching files needs {@code observe} or
 * {@code enforce}.
 */
@Configuration
public class ChatAttachmentClientConfig {

    @Bean
    @Qualifier(CHAT_ATTACHMENT_WEB_CLIENT)
    public WebClient chatAttachmentWebClient(@Value("${solesonic.chat.attachment.uri}") String chatAttachmentUri,
                                             @Value("${solesonic.jira.attachment.max-size}") DataSize maxSize,
                                             JsonMapper jsonMapper,
                                             BrokerIdentity brokerIdentity) {
        return WebClient.builder()
                .baseUrl(chatAttachmentUri)
                .codecs(configurer -> {
                    //The largest file that may be sent on; the default buffer is 256 KB.
                    configurer.defaultCodecs().maxInMemorySize(Math.toIntExact(maxSize.toBytes()));
                    configurer.defaultCodecs().jacksonJsonDecoder(new JacksonJsonDecoder(jsonMapper));
                })
                .filter(brokerIdentity.filter())
                .build();
    }
}
