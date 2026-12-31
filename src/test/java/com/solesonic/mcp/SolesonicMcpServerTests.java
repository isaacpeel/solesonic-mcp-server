package com.solesonic.mcp;

import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
class SolesonicMcpServerTests {

    @Autowired
    private McpSyncServer mcpSyncServer;

    @Test
    void contextLoads() {
    }

    @Test
    void theRunToolIsAdminOnlyToo() {
        Tool tool = mcpSyncServer.listTools().stream().filter(listed -> "woodpecker_get_run".equals(listed.name())).findFirst().orElseThrow();

        assertEquals(true, tool.meta().get("solesonic/adminOnly"));
        assertEquals(List.of("id", "run"), tool.inputSchema().get("required"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"woodpecker_start_pipeline", "woodpecker_get_pipeline_status"})
    void theDeployToolsAreRegisteredAsAdminOnly_withTheirInputs(String name) {
        Tool tool = mcpSyncServer.listTools().stream().filter(listed -> name.equals(listed.name())).findFirst().orElseThrow();

        assertFalse(tool.description().isBlank());
        assertEquals(Map.of("solesonic/adminOnly", true, "solesonic/requiredRole", "mcp-deploy-admin"), tool.meta());
        assertEquals(List.of("pipeline"), tool.inputSchema().get("required"));

        Map<?, ?> properties = (Map<?, ?>) tool.inputSchema().get("properties");
        boolean starts = "woodpecker_start_pipeline".equals(name);
        assertEquals(starts ? 4 : 2, properties.size());
        assertEquals(starts, properties.containsKey("branch"));
        assertEquals("string", ((Map<?, ?>) properties.get("pipeline")).get("type"));
        assertEquals("array", ((Map<?, ?>) properties.get("agents")).get("type"));

        if (starts) {
            Map<?, ?> next = (Map<?, ?>) ((Map<?, ?>) properties.get("next")).get("items");
            assertEquals(List.of("pipeline"), next.get("required"), next.toString());
        }
    }
}
