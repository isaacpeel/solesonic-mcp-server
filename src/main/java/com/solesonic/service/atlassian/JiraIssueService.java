package com.solesonic.service.atlassian;

import com.solesonic.mcp.security.identity.CallerIdentity;
import com.solesonic.model.atlassian.jira.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.Map;

import static com.solesonic.mcp.config.atlassian.AtlassianConstants.ATLASSIAN_API_WEB_CLIENT;
import static com.solesonic.service.atlassian.AtlassianConstants.*;

@Service
public class JiraIssueService {
    private static final Logger log = LoggerFactory.getLogger(JiraIssueService.class);


    @Value("${solesonic.llm.jira.cloud.id.path}")
    private String cloudIdPath;

    private final WebClient webClient;

    public JiraIssueService(@Qualifier(ATLASSIAN_API_WEB_CLIENT) WebClient webClient) {
        this.webClient = webClient;
    }

    public JiraIssue get(CallerIdentity callerIdentity, String issueId) {
        String[] basePathSegments = {EX, JIRA, cloudIdPath, REST_PATH, API_PATH, VERSION_PATH, ISSUE_PATH, issueId};

        JiraIssue jiraIssue = webClient.get()
                .uri(uriBuilder -> uriBuilder
                        .pathSegment(basePathSegments)
                        .build())
                .attributes(callerIdentity.requestAttributes())
                .exchangeToMono(response -> response.bodyToMono(JiraIssue.class))
                .block();

        log.debug("Jira issue successfully retrieved: {}", issueId);

        return jiraIssue;
    }

    public void delete(CallerIdentity callerIdentity, String issueId) {
        log.info("Deleting jira issue.");

        String[] basePathSegments = {EX, JIRA, cloudIdPath, REST_PATH, API_PATH, VERSION_PATH, ISSUE_PATH, issueId};

        webClient.delete()
                .uri(uriBuilder -> uriBuilder
                        .pathSegment(basePathSegments)
                        .build())
                .attributes(callerIdentity.requestAttributes())
                .exchangeToMono(response -> response.bodyToMono(Void.class))
                .block();

        log.info("Jira issue deleted: {}", issueId);
    }

    public Transitions getTransitions(CallerIdentity callerIdentity, String issueKey) {
        log.info("Fetching available transitions for issue: {}", issueKey);

        String[] basePathSegments = {EX, JIRA, cloudIdPath, REST_PATH, API_PATH, VERSION_PATH, ISSUE_PATH, issueKey, TRANSITIONS_PATH};

        Transitions transitions = webClient.get()
                .uri(uriBuilder -> uriBuilder
                        .pathSegment(basePathSegments)
                        .build())
                .attributes(callerIdentity.requestAttributes())
                .exchangeToMono(response -> response.bodyToMono(Transitions.class))
                .block();

        log.info("Transitions retrieved for issue: {}", issueKey);
        return transitions;
    }

    public void transitionIssue(CallerIdentity callerIdentity, String issueKey, String transitionId) {
        log.info("Transitioning issue {} with transition ID: {}", issueKey, transitionId);

        String[] basePathSegments = {EX, JIRA, cloudIdPath, REST_PATH, API_PATH, VERSION_PATH, ISSUE_PATH, issueKey, TRANSITIONS_PATH};

        Map<String, Map<String, String>> transitionPayload = Map.of(
                "transition", Map.of("id", transitionId)
        );

        webClient.post()
                .uri(uriBuilder -> uriBuilder
                        .pathSegment(basePathSegments)
                        .build())
                .attributes(callerIdentity.requestAttributes())
                .bodyValue(transitionPayload)
                .exchangeToMono(response -> response.bodyToMono(Void.class))
                .block();

        log.info("Issue {} transitioned successfully", issueKey);
    }
}
