package com.solesonic.service.atlassian;

import com.solesonic.mcp.security.identity.CallerIdentity;
import com.solesonic.model.atlassian.agile.Board;
import com.solesonic.model.atlassian.agile.BoardConfiguration;
import com.solesonic.model.atlassian.agile.Boards;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import static com.solesonic.mcp.config.atlassian.AtlassianConstants.ATLASSIAN_API_WEB_CLIENT;
import static com.solesonic.service.atlassian.AtlassianConstants.*;

/**
 * Jira Software (agile) boards, read as the caller. Intent parsing, JQL building and confirmations for agile work
 * live in the Jira agents (solesonic-agents), which call the {@code jira_*} tools.
 */
@Service
public class JiraAgileService {
    private static final Logger log = LoggerFactory.getLogger(JiraAgileService.class);

    @Value("${solesonic.llm.jira.cloud.id.path}")
    private String cloudIdPath;

    private final WebClient atlassianWebClient;

    public JiraAgileService(@Qualifier(ATLASSIAN_API_WEB_CLIENT) WebClient atlassianWebClient) {
        this.atlassianWebClient = atlassianWebClient;
    }

    public Boards listBoards(CallerIdentity callerIdentity) {
        String[] baseUri = {EX, JIRA, cloudIdPath, REST_PATH, AGILE_PATH, AGILE_VERSION_PATH, BOARD_PATH};

        Boards boards = atlassianWebClient.get()
                .uri(uriBuilder -> uriBuilder.pathSegment(baseUri).build())
                .attributes(callerIdentity.requestAttributes())
                .exchangeToMono(response -> response.bodyToMono(Boards.class))
                .block();

        log.info("All Jira boards retrieved successfully");
        return boards;
    }

    public Board getBoard(CallerIdentity callerIdentity, String boardId) {
        log.debug("Getting Jira board: {}", boardId);

        String[] base = {EX, JIRA, cloudIdPath, REST_PATH, AGILE_PATH, AGILE_VERSION_PATH, BOARD_PATH, boardId};

        return atlassianWebClient.get()
                .uri(uriBuilder -> uriBuilder.pathSegment(base).build())
                .attributes(callerIdentity.requestAttributes())
                .exchangeToMono(response -> response.bodyToMono(Board.class))
                .block();
    }

    public BoardConfiguration getBoardConfiguration(CallerIdentity callerIdentity, String boardId) {
        log.debug("Getting Jira board configuration: {}", boardId);

        String[] base = {EX, JIRA, cloudIdPath, REST_PATH, AGILE_PATH, AGILE_VERSION_PATH, BOARD_PATH, boardId, CONFIGURATION_PATH};

        return atlassianWebClient.get()
                .uri(uriBuilder -> uriBuilder.pathSegment(base).build())
                .attributes(callerIdentity.requestAttributes())
                .exchangeToMono(response -> response.bodyToMono(BoardConfiguration.class))
                .block();
    }
}
