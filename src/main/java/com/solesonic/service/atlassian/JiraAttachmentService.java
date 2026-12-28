package com.solesonic.service.atlassian;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.solesonic.mcp.exception.McpToolFailureException;
import com.solesonic.mcp.exception.atlassian.JiraException;
import com.solesonic.mcp.security.identity.BrokerIdentity;
import com.solesonic.mcp.security.identity.CallerIdentity;
import com.solesonic.model.atlassian.jira.Attachment;
import com.solesonic.model.atlassian.jira.Fields;
import com.solesonic.model.atlassian.jira.JiraIssue;
import com.solesonic.model.atlassian.jira.User;
import com.solesonic.model.atlassian.jira.operation.JiraToolResults.WriteResult;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.stereotype.Service;
import org.springframework.util.unit.DataSize;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static com.solesonic.mcp.config.atlassian.AtlassianConstants.ATLASSIAN_API_WEB_CLIENT;
import static com.solesonic.mcp.config.atlassian.AtlassianConstants.CHAT_ATTACHMENT_WEB_CLIENT;
import static com.solesonic.service.atlassian.AtlassianConstants.*;

/**
 * Puts a file from the user's chat on a Jira issue, and removes one the user added.
 * <p>
 * The agents pass only the chat attachment's id. The bytes come straight from llm-api, as the user, and go to Jira
 * as the user, so neither passes through an agent. Every check runs before the first request that changes Jira.
 */
@Service
public class JiraAttachmentService {
    private static final Logger log = LoggerFactory.getLogger(JiraAttachmentService.class);

    private static final String ATTACHMENTS = "attachments";
    private static final String ATTACHMENT = "attachment";
    private static final String MYSELF = "myself";
    private static final String FIELDS = "fields";
    private static final String FILE_PART = "file";
    private static final String UNNAMED = "attachment";
    /** Jira refuses a multipart upload without it (its cross-site request check). */
    private static final String ATLASSIAN_TOKEN_HEADER = "X-Atlassian-Token";
    private static final String NO_CHECK = "no-check";

    /** Shorter than the agents wait for a tool call, so they hear why. */
    private static final Duration FETCH_TIMEOUT = Duration.ofSeconds(30);

    private static final int FORBIDDEN = 403;
    private static final int NOT_FOUND = 404;
    private static final int TOO_LARGE = 413;

    private final WebClient jira;
    private final WebClient chatAttachments;
    private final DataSize maxSize;
    private final String cloudIdPath;
    private final String jiraUrlTemplate;

    private record ChatFile(String fileName, MediaType contentType, byte[] content) {
    }

    /** llm-api's body for a refusal. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Refusal(String message) {
    }

    public JiraAttachmentService(@Qualifier(ATLASSIAN_API_WEB_CLIENT) WebClient jira,
                                 @Qualifier(CHAT_ATTACHMENT_WEB_CLIENT) WebClient chatAttachments,
                                 @Value("${solesonic.jira.attachment.max-size}") DataSize maxSize,
                                 @Value("${solesonic.llm.jira.cloud.id.path}") String cloudIdPath,
                                 @Value("${jira.url.template}") String jiraUrlTemplate) {
        this.jira = jira;
        this.chatAttachments = chatAttachments;
        this.maxSize = maxSize;
        this.cloudIdPath = cloudIdPath;
        this.jiraUrlTemplate = jiraUrlTemplate;
    }

    /**
     * Uploads one of the caller's chat attachments to an issue.
     *
     * @param chatAttachmentId the chat attachment's UUID in llm-api
     */
    public WriteResult add(CallerIdentity callerIdentity, String issueKey, String chatAttachmentId) {
        String key = JiraOperationService.requireKey(issueKey);
        ChatFile file = fetch(callerIdentity, requireUuid(chatAttachmentId));

        MultipartBodyBuilder body = new MultipartBodyBuilder();
        body.part(FILE_PART, new ByteArrayResource(file.content()), file.contentType()).filename(file.fileName());

        try {
            jira.post()
                    .uri(builder -> builder.pathSegment(api(ISSUE_PATH, key, ATTACHMENTS)).build())
                    .attributes(callerIdentity.requestAttributes())
                    //Set here because the client defaults every request to JSON.
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .header(ATLASSIAN_TOKEN_HEADER, NO_CHECK)
                    .bodyValue(body.build())
                    .exchangeToMono(ClientResponse::releaseBody)
                    .block();
        } catch (JiraException refused) {
            throw explained(refused, switch (refused.getStatusCode()) {
                case FORBIDDEN -> "You don't have permission to add attachments to %s in Jira".formatted(key);
                case NOT_FOUND -> "%s wasn't found in Jira, or you can't see it".formatted(key);
                case TOO_LARGE -> "Jira refused %s for %s: it is over Jira's own limit on attachment size or count"
                        .formatted(file.fileName(), key);
                default -> null;
            });
        }

        log.info("Attached a {} byte file to {}", file.content().length, key);

        return result("jira_add_attachment", key, "Attached %s to %s".formatted(file.fileName(), key));
    }

    /**
     * Removes an attachment the caller added themselves. Jira alone would let someone with <i>Delete all
     * attachments</i> remove anyone's.
     *
     * @param attachmentId the attachment's numeric id in Jira
     */
    public WriteResult delete(CallerIdentity callerIdentity, String issueKey, String attachmentId) {
        String key = JiraOperationService.requireKey(issueKey);
        String id = JiraOperationService.requireId(attachmentId, "attachmentId");

        Attachment attachment = attachments(callerIdentity, key).stream()
                .filter(candidate -> id.equals(candidate.id()))
                .findFirst()
                .orElseThrow(() -> new McpToolFailureException("%s has no attachment with id %s".formatted(key, id)));

        String author = attachment.author() == null ? null : attachment.author().accountId();

        if (StringUtils.isBlank(author) || !author.equals(accountId(callerIdentity))) {
            throw new McpToolFailureException("%s on %s was added by someone else; only files you added can be removed here"
                    .formatted(attachment.filename(), key));
        }

        try {
            jira.delete()
                    .uri(builder -> builder.pathSegment(api(ATTACHMENT, id)).build())
                    .attributes(callerIdentity.requestAttributes())
                    .exchangeToMono(ClientResponse::releaseBody)
                    .block();
        } catch (JiraException refused) {
            throw explained(refused, switch (refused.getStatusCode()) {
                case FORBIDDEN -> "You don't have permission to remove attachments from %s in Jira".formatted(key);
                case NOT_FOUND -> "%s is already gone from %s".formatted(attachment.filename(), key);
                default -> null;
            });
        }

        log.info("Removed attachment {} from {}", id, key);

        return result("jira_delete_attachment", key, "Removed %s from %s".formatted(attachment.filename(), key));
    }

    // --- the chat's file -------------------------------------------------------------------------------------------

    private ChatFile fetch(CallerIdentity callerIdentity, UUID chatAttachmentId) {
        try {
            return chatAttachments.get()
                    .uri(builder -> builder.pathSegment(chatAttachmentId.toString()).build())
                    .attribute(BrokerIdentity.BROKER_USER, callerIdentity.userId())
                    .exchangeToMono(this::read)
                    .block(FETCH_TIMEOUT);
        } catch (McpToolFailureException refused) {
            throw refused;
        } catch (RuntimeException failure) {
            log.warn("Could not read chat attachment {}", chatAttachmentId, failure);
            throw new McpToolFailureException("The file couldn't be read from the chat, so nothing was sent to Jira");
        }
    }

    private Mono<ChatFile> read(ClientResponse response) {
        HttpStatus status = HttpStatus.resolve(response.statusCode().value());

        if (status == HttpStatus.UNPROCESSABLE_CONTENT) {
            return response.bodyToMono(Refusal.class)
                    .flatMap(refusal -> JiraAttachmentService.<ChatFile>refuse(StringUtils.defaultIfBlank(refusal.message(), "The file can't be read")))
                    .switchIfEmpty(refuse("The file can't be read"));
        }

        if (status == HttpStatus.NOT_FOUND) {
            return response.releaseBody().then(refuse("That file is no longer in the chat"));
        }

        if (status != HttpStatus.OK) {
            log.warn("llm-api answered {} for a chat attachment", response.statusCode());
            return response.releaseBody()
                    .then(refuse("The file couldn't be read from the chat, so nothing was sent to Jira"));
        }

        String givenName = response.headers().asHttpHeaders().getContentDisposition().getFilename();

        //llm-api names every file it serves, so this 200 is some other page or message, not the file.
        if (givenName == null) {
            log.warn("llm-api answered 200 without a file name for a chat attachment");
            return response.releaseBody()
                    .then(refuse("The file couldn't be read from the chat, so nothing was sent to Jira"));
        }

        String fileName = safeName(givenName);
        long size = response.headers().contentLength().orElse(-1);

        //Before the body is read, so an oversized file is never held in memory.
        if (size > maxSize.toBytes()) {
            return response.releaseBody().then(refuse("%s is %s, over the %s limit for files sent to Jira"
                    .formatted(fileName, megabytes(size), megabytes(maxSize.toBytes()))));
        }

        MediaType contentType = response.headers().contentType().orElse(MediaType.APPLICATION_OCTET_STREAM);

        return response.bodyToMono(byte[].class)
                .map(content -> new ChatFile(fileName, contentType, content))
                .switchIfEmpty(refuse(fileName + " is empty"));
    }

    private static <T> Mono<T> refuse(String message) {
        return Mono.error(() -> new McpToolFailureException(message));
    }

    /** The name is client-supplied at upload, and about to go into a multipart header. */
    private static String safeName(String name) {
        return StringUtils.defaultIfBlank(StringUtils.strip(name.replaceAll("[\\p{Cntrl}/\\\\]", "_")), UNNAMED);
    }

    // --- Jira ------------------------------------------------------------------------------------------------------

    private List<Attachment> attachments(CallerIdentity callerIdentity, String key) {
        JiraIssue issue;

        try {
            issue = jira.get()
                    .uri(builder -> builder.pathSegment(api(ISSUE_PATH, key)).queryParam(FIELDS, ATTACHMENT).build())
                    .attributes(callerIdentity.requestAttributes())
                    .exchangeToMono(answer -> answer.bodyToMono(JiraIssue.class))
                    .block();
        } catch (JiraException refused) {
            throw explained(refused, refused.getStatusCode() == NOT_FOUND
                    ? "%s wasn't found in Jira, or you can't see it".formatted(key) : null);
        }

        return Optional.ofNullable(issue)
                .map(JiraIssue::fields)
                .map(Fields::attachment)
                .orElse(List.of());
    }

    private String accountId(CallerIdentity callerIdentity) {
        User user = jira.get()
                .uri(builder -> builder.pathSegment(api(MYSELF)).build())
                .attributes(callerIdentity.requestAttributes())
                .exchangeToMono(answer -> answer.bodyToMono(User.class))
                .block();

        return user == null ? null : user.accountId();
    }

    /** The sentence for a refusal that has one; otherwise the refusal itself, which names Jira's status and message. */
    private static RuntimeException explained(JiraException refused, String sentence) {
        if (sentence == null) {
            return refused;
        }

        log.info("Jira refused an attachment call: {}", refused.getMessage());

        return new McpToolFailureException(sentence);
    }

    private String[] api(String... segments) {
        String[] prefix = {EX, JIRA, cloudIdPath, REST_PATH, API_PATH, VERSION_PATH};
        String[] path = new String[prefix.length + segments.length];
        System.arraycopy(prefix, 0, path, 0, prefix.length);
        System.arraycopy(segments, 0, path, prefix.length, segments.length);
        return path;
    }

    private WriteResult result(String operation, String key, String message) {
        return new WriteResult(operation, List.of(key), message, List.of(jiraUrlTemplate.replace("{key}", key)), false);
    }

    private static String megabytes(long bytes) {
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    private static UUID requireUuid(String chatAttachmentId) {
        try {
            return UUID.fromString(StringUtils.strip(StringUtils.defaultString(chatAttachmentId)));
        } catch (IllegalArgumentException notAnId) {
            throw new McpToolFailureException("attachmentId must be the id of a file in the chat");
        }
    }
}
