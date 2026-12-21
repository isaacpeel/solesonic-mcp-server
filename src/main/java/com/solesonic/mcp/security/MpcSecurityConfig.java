package com.solesonic.mcp.security;

import com.solesonic.mcp.security.identity.BrokerIdentity;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import com.solesonic.model.security.SecurityEventReason;
import com.solesonic.service.security.SecurityEventLogger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import static com.solesonic.model.security.SecurityEvent.AUTHENTICATION_FAILURE;
import static com.solesonic.model.security.SecurityEvent.AUTHORIZATION_DENIED;
import static jakarta.servlet.http.HttpServletResponse.SC_FORBIDDEN;
import static jakarta.servlet.http.HttpServletResponse.SC_UNAUTHORIZED;
import static org.springframework.http.HttpMethod.*;
import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@ConditionalOnProperty(name = "solesonic.agent.security.enabled", havingValue = "true", matchIfMissing = true)
public class MpcSecurityConfig {
    private static final Logger log = LoggerFactory.getLogger(MpcSecurityConfig.class);

    private static final String EXPIRED_MARKER = "expired";
    private static final String SIGNATURE_MARKER = "signature";
    private static final String ISSUER_MARKER = "the iss claim";
    private static final String AUDIENCE_MARKER = "the aud claim";

    public static final String SCOPE_ = "SCOPE_";
    public static final String SCOPE = "scope";
    public static final String WWW_AUTHENTICATE = "WWW-Authenticate";
    public static final String WELL_KNOWN_OAUTH_PROTECTED_RESOURCE = "/.well-known/oauth-protected-resource";

    private static final List<String> ALLOWED_HEADERS = List.of(
            "Authorization",
            "WWW-Authenticate",
            "Content-Type",
            "Cache-Control",
            "Expires",
            "mcp-protocol-version",
            "Mcp-Session-Id"
    );
    public static final String MCP_PREFIX = "/mcp/**";

    private final AuthoritiesService authoritiesService;
    private final SecurityEventLogger securityEventLogger;

    @Value("${spring.security.oauth2.resourceserver.jwt.jwk-set-uri:}")
    private String jwkSetUri;

    @Value("${" + JwsAlgorithmPolicy.PROPERTY + ":" + JwsAlgorithmPolicy.DEFAULT + "}")
    private List<String> jwsAlgorithms;

    @Value("${cors.allowed.origins}")
    private List<String> allowedOrigins;

    @Value("${solesonic.mcp.resource}")
    private String baseResource;

    @Value("${solesonic.mcp.scopes}")
    private List<String> scopes;

    @Value("${spring.security.oauth2.resourceserver.jwt.issuer-uri}")
    private String issuerUri;

    public MpcSecurityConfig(AuthoritiesService authoritiesService, SecurityEventLogger securityEventLogger) {
        this.authoritiesService = authoritiesService;
        this.securityEventLogger = securityEventLogger;
    }

    @Value("${solesonic.identity.agent-client-prefix:agent-}")
    private String agentClientPrefix;

    @Value("${solesonic.identity.agent-audience:solesonic-mcp}")
    private String agentAudience;

    @Bean
    @ConditionalOnProperty(name = "spring.security.oauth2.resourceserver.jwt.jwk-set-uri")
    public JwtDecoder jwtDecoder() {
        JwtDecoder decoder = JwsAlgorithmPolicy.jwkSetDecoder(jwkSetUri, jwsAlgorithms);

        //Agentic identity: a token an agent exchanged must have been exchanged for this server.
        if (decoder instanceof NimbusJwtDecoder nimbusJwtDecoder) {
            nimbusJwtDecoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefault(),
                    new AgentAudienceValidator(agentClientPrefix, agentAudience)));
        }

        return decoder;
    }

    @Bean
    public JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter authoritiesConverter = new JwtGrantedAuthoritiesConverter();
        authoritiesConverter.setAuthorityPrefix(SCOPE_);
        authoritiesConverter.setAuthoritiesClaimName(SCOPE);

        JwtAuthenticationConverter jwtAuthenticationConverter = new JwtAuthenticationConverter();
        jwtAuthenticationConverter.setJwtGrantedAuthoritiesConverter(jwt -> {
            Collection<GrantedAuthority> grantedAuthorities = authoritiesConverter.convert(jwt);
            Collection<GrantedAuthority> groupAuthorities = authoritiesService.extractGroupAuthorities(jwt);
            Collection<GrantedAuthority> roleAuthorities = authoritiesService.extractRoleAuthorities(jwt);

            roleAuthorities.forEach(grantedAuthority -> log.debug(grantedAuthority.getAuthority()));

            return Stream.of(grantedAuthorities, groupAuthorities, roleAuthorities)
                    .flatMap(Collection::stream)
                    .toList();
        });

        return jwtAuthenticationConverter;
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();

        configuration.setAllowedOrigins(allowedOrigins);
        configuration.setAllowedMethods(List.of(GET.name(), OPTIONS.name(), POST.name()));

        configuration.setAllowedHeaders(ALLOWED_HEADERS);
        configuration.setExposedHeaders(ALLOWED_HEADERS);

        configuration.setAllowCredentials(true);
        UrlBasedCorsConfigurationSource urlBasedCorsConfigurationSource = new UrlBasedCorsConfigurationSource();
        urlBasedCorsConfigurationSource.registerCorsConfiguration("/**", configuration);

        return urlBasedCorsConfigurationSource;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, BrokerIdentity brokerIdentity) {
        http
                .exceptionHandling(config -> config
                        .accessDeniedHandler(accessDeniedHandler())
                        .authenticationEntryPoint(authenticationEntryPoint())
                )
                .csrf(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(authz ->
                        authz.requestMatchers(WELL_KNOWN_OAUTH_PROTECTED_RESOURCE).permitAll()
                        .requestMatchers(HttpMethod.OPTIONS, MCP_PREFIX).permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt
                                .decoder(jwtDecoder())
                                .jwtAuthenticationConverter(jwtAuthenticationConverter())
                        )
                        .protectedResourceMetadata(metadata -> metadata
                                .protectedResourceMetadataCustomizer(builder -> builder
                                        .authorizationServer(issuerUri)
                                        .scopes(scopeList -> scopeList.addAll(scopes))
                                )
                        )
                );

        //Agentic identity: remembers each caller's token so broker calls can be made as that user.
        http.addFilterAfter(brokerIdentity.captureFilter(), BearerTokenAuthenticationFilter.class);

        http.cors(cors -> cors.configurationSource(corsConfigurationSource()));

        SecurityContextHolder.setStrategyName(SecurityContextHolder.MODE_INHERITABLETHREADLOCAL);

        return http.build();
    }

    private AuthenticationEntryPoint authenticationEntryPoint() {
        return (request, response, authenticationException) -> {
            securityEventLogger.log(AUTHENTICATION_FAILURE, request, SC_UNAUTHORIZED, reason(authenticationException));

            response.setContentType(APPLICATION_JSON_VALUE);
            response.setStatus(SC_UNAUTHORIZED);
            // RFC 9728 challenge: MCP clients discover the resource metadata (and from it the
            // authorization server) via resource_metadata, and take the scopes to request from scope.
            response.setHeader(WWW_AUTHENTICATE, "Bearer resource_metadata=\"%s%s\", scope=\"%s\""
                    .formatted(baseResource, WELL_KNOWN_OAUTH_PROTECTED_RESOURCE, String.join(" ", scopes)));
        };
    }

    private AccessDeniedHandler accessDeniedHandler() {
        return (request, response, _) -> {
            securityEventLogger.log(AUTHORIZATION_DENIED, request, SC_FORBIDDEN, SecurityEventReason.INSUFFICIENT_AUTHORITY);

            response.sendError(SC_FORBIDDEN, "Access Denied");
        };
    }

    /**
     * Maps the failure to the closed reason enum in one place. The JWT validators cannot see the
     * request, so the entry point reads it back off the exception instead — an
     * {@link OAuth2AuthenticationException} carries an {@code OAuth2Error} whose description
     * distinguishes the cases, which keeps the validators themselves pure.
     */
    private static SecurityEventReason reason(AuthenticationException authenticationException) {
        if (!(authenticationException instanceof OAuth2AuthenticationException oauth2AuthenticationException)) {
            // Nothing decoded a token at all: the request arrived without one.
            return SecurityEventReason.MISSING_TOKEN;
        }

        String description = oauth2AuthenticationException.getError().getDescription();

        if (description == null) {
            return SecurityEventReason.MALFORMED_TOKEN;
        }

        String lowerCaseDescription = description.toLowerCase(Locale.ROOT);

        if (lowerCaseDescription.contains(EXPIRED_MARKER)) {
            return SecurityEventReason.EXPIRED_TOKEN;
        }

        if (lowerCaseDescription.contains(SIGNATURE_MARKER)) {
            return SecurityEventReason.INVALID_SIGNATURE;
        }

        if (lowerCaseDescription.contains(ISSUER_MARKER)) {
            return SecurityEventReason.WRONG_ISSUER;
        }

        if (lowerCaseDescription.contains(AUDIENCE_MARKER)) {
            return SecurityEventReason.WRONG_AUDIENCE;
        }

        return SecurityEventReason.MALFORMED_TOKEN;
    }
}
