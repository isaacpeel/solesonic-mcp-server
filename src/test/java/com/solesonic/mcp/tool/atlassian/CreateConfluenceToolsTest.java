package com.solesonic.mcp.tool.atlassian;

import com.solesonic.mcp.security.identity.CallerIdentity;
import com.solesonic.model.atlassian.confluence.Page;
import com.solesonic.service.atlassian.ConfluencePageService;
import com.solesonic.testsupport.RecordingExchangeFunction;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class CreateConfluenceToolsTest {

    private static final CallerIdentity CALLER = new CallerIdentity(UUID.fromString("7d0f7a0e-4a8f-4b83-9a55-0f2f7c3c2b11"));

    @Test
    void pageUri_usesTheWebLinkConfluenceReturns() {
        RecordingExchangeFunction backend = new RecordingExchangeFunction();
        backend.respondWithJson("""
                {"id":"78774273","title":"DGX Spark Best LLM Inference Engines Working Recipes","spaceId":"16154645",
                 "_links":{"editui":"/pages/resumedraft.action?draftId=78774273",
                           "webui":"/spaces/IBR/pages/78774273/DGX+Spark+Best+LLM+Inference+Engines+Working+Recipes",
                           "tinyui":"/x/AQCyBA",
                           "base":"https://izzy-bot.atlassian.net/wiki"}}
                """);
        Page created = new ConfluencePageService(backend.webClient()).createPage(CALLER, new Page());

        assertThat(CreateConfluenceTools.pageUri(created)).isEqualTo(
                "https://izzy-bot.atlassian.net/wiki/spaces/IBR/pages/78774273/DGX+Spark+Best+LLM+Inference+Engines+Working+Recipes");
    }

    @Test
    void pageUri_withoutLinks_fallsBackToThePageIdUrl() {
        Page page = new Page();
        page.setId("78774273");

        assertThat(CreateConfluenceTools.pageUri(page))
                .isEqualTo("https://izzy-bot.atlassian.net/wiki/pages/viewpage.action?pageId=78774273");
    }
}
