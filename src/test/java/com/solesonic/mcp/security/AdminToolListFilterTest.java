package com.solesonic.mcp.security;

import com.solesonic.mcp.tool.woodpecker.WoodpeckerTools;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AdminToolListFilterTest {

    private final AdminToolListFilter filter = new AdminToolListFilter();
    private final Tool admin = tool(new WoodpeckerTools.AdminOnly().getMeta());

    private static Tool tool(Map<String, Object> meta) {
        return Tool.builder("a_tool", Map.of("type", "object")).meta(meta).build();
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    private void expect(boolean adminToolVisible) {
        assertEquals(adminToolVisible, filter.isVisible(McpTransportContext.EMPTY, admin));
        assertTrue(filter.isVisible(McpTransportContext.EMPTY, tool(null)));
        assertTrue(filter.isVisible(McpTransportContext.EMPTY, tool(Map.of("other", true))));
    }

    private static void signIn(String authority) {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("user", "", authority));
    }

    @Test
    void anAdministratorAndTheCatalogRoleSeeAdminTools() {
        signIn("ROLE_MCP-DEPLOY-ADMIN");
        expect(true);
        signIn("ROLE_MCP-TOOL-CATALOG");
        expect(true);
    }

    @Test
    void nobodyElseDoes_andEveryOtherToolStaysVisible() {
        signIn("ROLE_MCP-WEB-SEARCH");
        expect(false);
        SecurityContextHolder.clearContext();
        expect(false);
    }
}
