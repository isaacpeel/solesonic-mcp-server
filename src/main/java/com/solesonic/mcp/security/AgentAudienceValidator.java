package com.solesonic.mcp.security;

import org.apache.commons.lang3.StringUtils;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.List;

/**
 * Agentic identity: a token whose authorized party ({@code azp}) is an agent's Keycloak client ({@code agent-*})
 * must name this server in its audience. An agent gets such a token only by exchanging the user's token for this
 * server (scope {@code aud-solesonic-mcp}, an edge Keycloak allows only the Jira specialists), so an agent can't
 * replay a token that was meant for another agent. Tokens from llm-api and other MCP clients are not agent tokens
 * and pass unchanged.
 * <p>
 * The error description says "the aud claim", which {@code MpcSecurityConfig} logs as a wrong-audience failure.
 */
public class AgentAudienceValidator implements OAuth2TokenValidator<Jwt> {

    static final String AUTHORIZED_PARTY = "azp";

    private final String agentClientPrefix;
    private final String audience;

    public AgentAudienceValidator(String agentClientPrefix, String audience) {
        this.agentClientPrefix = agentClientPrefix;
        this.audience = audience;
    }

    @Override
    public OAuth2TokenValidatorResult validate(Jwt jwt) {
        String authorizedParty = jwt.getClaimAsString(AUTHORIZED_PARTY);

        if (StringUtils.isBlank(agentClientPrefix) || authorizedParty == null || !authorizedParty.startsWith(agentClientPrefix)) {
            return OAuth2TokenValidatorResult.success();
        }

        List<String> audiences = jwt.getAudience();

        if (audiences != null && audiences.contains(audience)) {
            return OAuth2TokenValidatorResult.success();
        }

        return OAuth2TokenValidatorResult.failure(new OAuth2Error(OAuth2ErrorCodes.INVALID_TOKEN,
                "An agent token must have %s in the aud claim".formatted(audience), null));
    }
}
