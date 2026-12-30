# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Build & Test
Use intellij MCP tools to build and test.
Run configurations should be used when possible.
If a run configuration doesn't exist, create one.

JDK 25 + Netty requires `--enable-native-access=ALL-UNNAMED`. Surefire already sets it in `pom.xml`; add it as a VM option in IntelliJ run configurations and when running the jar directly.

Stack: Java 25, Spring Boot 4, Spring AI 2. Runtime dependencies: Redis (chat memory + Jira idempotency keys) and the OpenAI API (`OPENAI_API_KEY`).

## Architecture

Top-level packages under `com.solesonic`, layered rather than parallel:

- **`mcp/`** — the MCP protocol surface: tools, prompts, security, and typed HTTP clients for external APIs.
- **`service/` + `model/`** — external integrations (Atlassian, Tavily, Gmail) and their record models.

The Jira workflows (story drafting, agile intent parsing, confirmations) moved to `solesonic-agents` (`agents/jira-agent`). This server keeps every Jira tool, as small non-interactive `jira_*` operations (`JiraOperationTools`); see `docs/tools.md`.

The NBA agent and the A2A server it was served by moved to `solesonic-agents` (`agents/nba-agent`, Python). This server has no A2A endpoints.

### MCP tools and prompts

Tools are plain `@Service` beans with `@McpTool`-annotated methods (`mcp/tool/**`); Spring AI's annotation scanning registers them — there is no `ToolCallbackProvider` bean. Each tool method carries `@PreAuthorize("hasAuthority('ROLE_MCP-...')")`, enforced by `@EnableMethodSecurity`. A tool with `solesonic/adminOnly` in its `_meta` (`metaProvider`) is also left out of `tools/list` for callers without an admin role (`AdminToolListFilter`). `SolesonicTool.availableTools(Class...)` reflects over `@McpTool` methods to build a tool list for prompt injection.

Prompts are `@McpPrompt` methods in `mcp/prompt/PromptProvider`, rendered from StringTemplate `.st` files under `src/main/resources/prompt/**` via `PromptUtil.buildPromptResult`. Graph nodes render the same `.st` files directly with Spring AI `PromptTemplate`.

Only `woodpecker_start_pipeline` elicits: it asks for approval itself (`DeployApproval`). Approval of Jira writes happens in the agents, and every Jira write takes an `idempotencyKey` (`JiraIdempotencyStore`). Long-running tools stream progress via `ProgressReporter` (`mcp/progress`) over `McpSyncRequestContext`.

### Security

OAuth2 Resource Server (JWT). `AuthoritiesService` maps the `groups` claim to `GROUP_<NAME>` and the `roles` claim to `ROLE_<NAME>` (uppercased); scopes become `SCOPE_*`. `/.well-known/oauth-protected-resource` is public; everything else authenticates. The whole `MpcSecurityConfig` is gated on `solesonic.agent.security.enabled` (`MpcSecurityDisabledConfig` is the alternative).

Outbound per-user calls never read `SecurityContextHolder` — work may run on pooled threads that don't inherit it. Entry points (`@McpTool` methods) capture `CallerIdentity.requireCurrent()` once; every Atlassian/Gmail service method takes it as its first parameter and sets `.attributes(callerIdentity.requestAttributes())`. `AtlassianRequestAuthorizationFilter` / `GoogleRequestAuthorizationFilter` read it from the request attribute, broker a fresh token, and fail loudly if it's missing. `AtlassianErrorResponseFilter` turns non-2xx Atlassian responses into `JiraException`s (services use `exchangeToMono`, which bypasses default status handlers). A token whose `azp` is an agent client (`agent-*`) must carry audience `solesonic-mcp` (`AgentAudienceValidator`).

### Configuration

Flat `.properties` only (no YAML). `application.properties` holds defaults with `${ENV_VAR}` placeholders; profile files are `local`, `prod` (port 9443, actuator off), `prod-nginx` (forwarded headers), and `ssl` (PEM cert paths under `/run/secrets`). A root `.env` is loaded by spring-dotenv; OS environment variables take precedence. Tests use `@ActiveProfiles("test")` with dummy values in `src/test/resources/application-test.properties` — new required env vars must be added there or `contextLoads` fails.

Jackson 3 (`tools.jackson`) is the mapper API; only annotations come from `com.fasterxml.jackson.annotation`. Inject the configured `JsonMapper` bean rather than constructing one.

## Documentation

`docs/` is user-facing reference (endpoints, tools, security, configuration, prompts, deployment). Update the relevant page when behavior or configuration changes.
