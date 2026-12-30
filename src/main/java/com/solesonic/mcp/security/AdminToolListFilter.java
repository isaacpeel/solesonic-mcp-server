package com.solesonic.mcp.security;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpServer.SyncSpecification;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import org.springframework.ai.mcp.customizer.McpServerCustomizer;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.Set;

/**
 * Leaves admin-only tools out of {@code tools/list} for callers who can't use them. A tool is one when its {@code _meta}
 * says so ({@link #ADMIN_ONLY}). This hides and doesn't protect: a hidden tool can still be called by name, so each needs
 * its {@code @PreAuthorize} too.
 */
@Component
public class AdminToolListFilter implements McpServerCustomizer<SyncSpecification<?>> {

    public static final String ADMIN_ONLY = "solesonic/adminOnly";

    /**
     * The administrators' role, and the one of llm-api's service account, which lists the tools for chat and may not run
     * them.
     */
    private static final Set<String> SEES_ADMIN_TOOLS = Set.of("ROLE_MCP-DEPLOY-ADMIN", "ROLE_MCP-TOOL-CATALOG");

    @Override
    public void customize(SyncSpecification<?> specification) {
        specification.addToolFilter(this::isVisible);
    }

    /** Must not throw: that would fail the whole list. Sync handlers run on the request's thread, which has the caller. */
    boolean isVisible(McpTransportContext transportContext, Tool tool) {
        if (tool.meta() == null || !Boolean.TRUE.equals(tool.meta().get(ADMIN_ONLY))) {
            return true;
        }

        Authentication caller = SecurityContextHolder.getContext().getAuthentication();

        return caller != null && caller.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch(authority -> authority != null && SEES_ADMIN_TOOLS.contains(authority));
    }
}
