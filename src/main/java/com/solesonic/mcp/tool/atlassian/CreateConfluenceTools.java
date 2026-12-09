package com.solesonic.mcp.tool.atlassian;

import com.solesonic.mcp.security.identity.CallerIdentity;
import com.solesonic.model.atlassian.confluence.Body;
import com.solesonic.model.atlassian.confluence.Links;
import com.solesonic.model.atlassian.confluence.Page;
import com.solesonic.model.atlassian.confluence.Storage;
import com.solesonic.service.atlassian.ConfluencePageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

import static com.solesonic.service.atlassian.ConfluenceConstants.STORAGE_FORMAT;

@Component
@SuppressWarnings("unused")
public class CreateConfluenceTools {
    private static final Logger log = LoggerFactory.getLogger(CreateConfluenceTools.class);

    public static final String CREATE_CONFLUENCE_PAGE = "create_confluence_page";
    public static final String DEFAULT_SPACE_ID = "16154645";
    public static final String CONFLUENCE_FALLBACK_URL_TEMPLATE = "https://izzy-bot.atlassian.net/wiki/pages/viewpage.action?pageId={pageId}";

    private static final String CREATE_CONFLUENCE_PAGE_DESCRIPTION = """
            Creates a new Confluence page in the default workspace space and returns its identifiers.
            """;

    private final ConfluencePageService confluencePageService;

    public CreateConfluenceTools(ConfluencePageService confluencePageService) {
        this.confluencePageService = confluencePageService;
    }

    public record CreateConfluencePageResponse(String pageId, String pageUri) {}
    public record CreateConfluencePageRequest(
            @McpToolParam(description = "Required page title. Make it clear, specific, and searchable.") String title,
            @McpToolParam(description = "Required page body. Prefer Confluence 'storage' format; plain text accepted.") String content) {}

    @SuppressWarnings("unused")
    @McpTool(name = CREATE_CONFLUENCE_PAGE, description = CREATE_CONFLUENCE_PAGE_DESCRIPTION)
    public CreateConfluencePageResponse createConfluencePage(CreateConfluencePageRequest request) {
        log.debug("Invoking create confluence page function");
        log.debug("Title: {}", request.title);
        log.debug("Content length: {}", request.content != null ? request.content.length() : 0);

        Page page = new Page();
        page.setTitle(request.title);
        page.setSpaceId(DEFAULT_SPACE_ID);
        page.setStatus("current");

        Body body = new Body();
        Storage storage = new Storage();
        storage.setRepresentation(STORAGE_FORMAT);
        storage.setValue(request.content != null ? request.content : "");
        body.setStorage(storage);
        page.setBody(body);

        Page createdPage = confluencePageService.createPage(CallerIdentity.requireCurrent(), page);
        log.debug("Created confluence page: {}", createdPage.getId());
        String pageUri = pageUri(createdPage);
        log.debug("Using page uri: {}", pageUri);
        return new CreateConfluencePageResponse(createdPage.getId(), pageUri);
    }

    /**
     * Builds the browser URL from the links Confluence returns, e.g.
     * {@code https://izzy-bot.atlassian.net/wiki} + {@code /spaces/IBR/pages/78774273/Title}.
     */
    static String pageUri(Page page) {
        Links links = page.getLinks();
        if (links != null && links.getBase() != null && links.getWebui() != null) {
            return links.getBase() + links.getWebui();
        }

        log.warn("Confluence response for page {} had no web link; using fallback URL", page.getId());
        return CONFLUENCE_FALLBACK_URL_TEMPLATE.replace("{pageId}", page.getId());
    }
}
