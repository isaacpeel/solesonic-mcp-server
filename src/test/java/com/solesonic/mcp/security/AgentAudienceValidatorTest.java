package com.solesonic.mcp.security;

import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentAudienceValidatorTest {

    private final AgentAudienceValidator validator = new AgentAudienceValidator("agent-", "solesonic-mcp");

    private static Jwt token(String azp, List<String> audience) {
        Jwt.Builder builder = Jwt.withTokenValue("t").header("alg", "ES256").subject("user")
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60)).audience(audience);
        if (azp != null) {
            builder.claim("azp", azp);
        }
        return builder.build();
    }

    @Test
    void anAgentToken_forThisServer_passes() {
        assertFalse(validator.validate(token("agent-jira-stories", List.of("solesonic-mcp"))).hasErrors());
    }

    @Test
    void anAgentToken_forAnotherAudience_fails_asAWrongAudience() {
        var result = validator.validate(token("agent-jira-stories", List.of("agent-jira")));

        assertTrue(result.hasErrors());
        assertTrue(result.getErrors().iterator().next().getDescription().contains("the aud claim"));
    }

    @Test
    void nonAgentTokens_areNotChecked() {
        assertFalse(validator.validate(token("solesonic-mcp", List.of("account"))).hasErrors());
        assertFalse(validator.validate(token(null, List.of())).hasErrors());
    }
}
