# Configuration

Overview
- Configuration is flat properties (no YAML). Defaults are in src/main/resources/*.properties
- A .env at the project root is loaded automatically by spring-dotenv
- Precedence: OS environment variables override .env values
- Activate profiles with SPRING_PROFILES_ACTIVE (e.g., prod,ssl)

Key properties (environment variables in parentheses)
- Application
  - spring.application.name=solesonic-mcp-server
  - server.port=9443
- Security (OAuth2 Resource Server - JWT)
  - spring.security.oauth2.resourceserver.jwt.issuer-uri=(${ISSUER_URI})
  - spring.security.oauth2.resourceserver.jwt.jwk-set-uri=(${JWK_SET_URI})
  - spring.security.oauth2.resourceserver.jwt.jws-algorithms=(${JWT_JWS_ALGORITHMS:ES256})   # accepted signature algorithms; RSA (RS*, PS*) is refused at startup
  - solesonic.mcp.resource=(${MCP_REGISTRATION_ENDPOINT})   # base URL used in the 401 WWW-Authenticate challenge
  - solesonic.mcp.scopes=profile,email,roles,solesonic-mcp-audience,mcp-roles
    - Advertised as `scopes_supported` in /.well-known/oauth-protected-resource and as `scope` in the 401 challenge. MCP clients that register dynamically request exactly these. See ./authorization.md.
- MCP server identity (informational)
  - spring.ai.mcp.server.name=solesonic-mcp-server
  - spring.ai.mcp.server.version=1.0.0
  - spring.ai.mcp.server.type=sync
- MCP server session timeouts
  - spring.ai.mcp.server.request-timeout=1000s
    - Bounds server-initiated requests (elicitation, sampling, roots). Does not affect tool execution or inbound client requests.
    - Spring AI defaults to 20s, which is shorter than a human takes to answer a confirmation prompt. The late answer then comes back as HTTP 500 on POST /mcp — see ./elicitation.md.
    - Keep it in application.properties so every profile inherits it, not in a single profile.
  - spring.ai.mcp.server.streamable-http.keep-alive-interval=600s
  - spring.ai.mcp.server.streamable-http.session-idle-timeout (Spring AI default 30m, not set here)
    - A session with no client request for this long is dropped; the client must then start a new one. Replies to keep-alive pings count as requests, so keep this longer than the keep-alive interval. Pings only reach a client that holds its event stream open.
    - Idle sessions are checked for once per timeout, so one can last almost twice as long. `0` disables expiry; don't, as sessions then never expire (CVE-2026-59490).
  - spring.ai.mcp.server.streamable-http.max-sessions (Spring AI default 10000, not set here)
  - Request bodies over 16 MiB are rejected with HTTP 413. No property changes this limit.
- Web Search (Tavily)
  - websearch.provider=tavily
  - tavily.api.key=(${TAVILY_API_KEY})
  - tavily.api.backup-key=(${TAVILY_BACKUP_API_KEY:}) (optional; used when the first key's plan limit is reached)
  - tavily.api.endpoint=(${TAVILY_API_ENDPOINT:https://api.tavily.com/search})
  - websearch.default.max-results=10
  - websearch.advanced.max-results=25
  - websearch.news.max-results=20
  - websearch.extract.max-urls=5
  - websearch.default.depth=basic   # basic|advanced (provider-specific)
- Jira tools
  - jira.api.uri=https://api.atlassian.com
  - jira.url.template=(${JIRA_URL_TEMPLATE})
  - solesonic.llm.jira.cloud.id.path=(${JIRA_CLOUD_ID_PATH})
  - solesonic.llm.jira.assignee.page-size=100
    - Assignable users requested per page (`jira_assignable_users` reads one page).
  - solesonic.jira.default-project-id=(${JIRA_DEFAULT_PROJECT_ID:10000}) — the project `jira_create_issue`, `jira_field_metadata` and `jira_assignable_users` use when none is named.
  - solesonic.identity.agent-client-prefix=agent- and solesonic.identity.agent-audience=solesonic-mcp — a token whose `azp` starts with the prefix must carry the audience.
- Gmail
  - google.api.uri=https://gmail.googleapis.com
- GitHub
  - github.api.uri=https://api.github.com

- Woodpecker (deploy tools)
  - woodpecker.api.uri=(${WOODPECKER_URL:https://ci.izzy-bot.com})
  - woodpecker.api.token=(${WOODPECKER_API_TOKEN}) — required. A personal token of a Woodpecker user, with all of that user's rights. Resetting it in Woodpecker revokes every token of that user.
  - woodpecker.owner, woodpecker.agents-repository — the GitHub owner, and the repository that deploys a selection of agents
  - woodpecker.sequence.interval=PT5S — how often to look whether the next of several deploys can start
  - woodpecker.repositories — the repositories that have a deploy pipeline, separated by commas. A deploy takes the branch the user names, else the branch with the highest version for a name (`2.1.1`), else the default branch.

- Redis
  - Chat memory and the Jira idempotency keys use the server set by `REDIS_HOST`/`REDIS_PORT`. Inside the Docker network that is `solesonic-mcp-redis:6379`.
  - The `local` profile overrides the port to 6380, the host port `docker/docker-compose.yml` publishes for `solesonic-mcp-redis`. Start it with `docker compose -f docker/docker-compose.yml up -d solesonic-mcp-redis`.

- Jira idempotency keys (Redis)
  - A Redisson client on the same server as `spring.data.redis.*`, created lazily on the first Jira write.
  - Keys `mcp:jira:idem:<user>:<idempotencyKey>`: `PENDING` for at most 10 minutes while a write runs, then the write's result for 7 days. See ./tools.md.

- GitHub idempotency keys (Redis)
  - The same Redisson client. Keys `mcp:github:idem:<user>:<idempotencyKey>`: `PENDING` for at most 10 minutes while a write runs or its outcome is unknown, then the write's result for 7 days. See ./tools.md.

- Jira attachments
  - solesonic.chat.attachment.uri=(${CHAT_ATTACHMENT_URL}) — required. llm-api's `/broker/attachments` endpoint, the full path up to the id, e.g. https://api.example.com/<base-uri>/broker/attachments
  - Called only with the user's delegated token, so attaching files needs `solesonic.identity.broker` set to `observe` or `enforce` (below).
  - solesonic.jira.attachment.max-size=(${JIRA_ATTACHMENT_MAX_SIZE:20MB}) — the largest file sent to Jira; each upload is held in memory. Raising it above 20 MB has no effect unless the chat's own upload limits rise too: the UI's `MAX_UPLOAD_BYTES`, llm-api's `spring.servlet.multipart.*` and nginx's `client_max_body_size`. Jira has its own limit as well.

- Google Token Broker (external service)
  - google.token.broker.uri=(${GOOGLE_TOKEN_BROKER_URL}) — the full endpoint path, e.g. https://api.example.com/broker/google/token
  - Reuses the atlassian-token-broker client credentials registration below; there are no separate Google client-id/secret properties. The service account behind that client needs the `token-mint-gmail` role.

- GitHub Token Broker (external service)
  - github.token.broker.uri=(${GITHUB_TOKEN_BROKER_URL}) — required. The full endpoint path, e.g. https://api.example.com/broker/github/token
  - Reuses the atlassian-token-broker client credentials registration below. Called with the user's delegated token when `solesonic.identity.broker` is `enforce`.
  - Tokens aren't cached: every GitHub request asks the broker.

- Atlassian Token Broker (external service)
  - atlassian.token.broker.uri=(${ATLASSIAN_TOKEN_BROKER_URL})
  - spring.security.oauth2.client.provider.atlassian-token-broker.token-uri=(${ATLASSIAN_TOKEN_BROKER_ISSUER_URI})
  - spring.security.oauth2.client.registration.atlassian-token-broker.client-id=(${ATLASSIAN_TOKEN_BROKER_CLIENT_ID})
  - spring.security.oauth2.client.registration.atlassian-token-broker.client-secret=(${ATLASSIAN_TOKEN_BROKER_CLIENT_SECRET})
  - spring.security.oauth2.client.registration.atlassian-token-broker.authorization-grant-type=client_credentials
  - spring.security.oauth2.client.registration.atlassian-token-broker.scope=(${ATLASSIAN_TOKEN_BROKER_SCOPES})

- Broker calls as the user (agentic identity)
  - solesonic.identity.broker=(${IDENTITY_BROKER:off}) — `off`: broker calls use the client-credentials token above (the service account names the user in the body). `observe`: each call uses the user's own token when it can, falling back to client credentials. `enforce`: only the user's own token; a call that can't be made as the user fails.
  - solesonic.identity.broker-scope=aud-token-broker — the Keycloak client scope that gives the exchanged token audience `token-broker`.
  - How: every authenticated MCP request's bearer token (llm-api's on-behalf-of token) is remembered per user, in memory, until it expires. A broker call for that user exchanges it at Keycloak (standard token exchange, as the atlassian-token-broker client) and sends the result, whose `sub` is the user. The broker client must be in the incoming token's audience: llm-api adds it with the `aud-mcp-token-broker` scope (`IDENTITY_MCP_EXCHANGE_SCOPE`). Graph work that runs longer than the user's token (about five minutes) falls back (observe) or fails (enforce).

SSL profile (ssl)
- src/main/resources/application-ssl.properties
  - server.ssl.key-alias=tomcat
  - server.ssl.enabled-protocols=TLSv1.2,TLSv1.3
  - server.ssl.ciphers=TLS_AES_128_GCM_SHA256,TLS_AES_256_GCM_SHA384

Examples
- Local overrides
  - export ISSUER_URI=https://<your-issuer>
  - export JWK_SET_URI=https://<your-domain>/.well-known/jwks.json
  - export TAVILY_API_KEY=<your-tavily-api-key>
  - export TAVILY_API_ENDPOINT=https://api.tavily.com/search
  - export SPRING_PROFILES_ACTIVE=prod,ssl
  - export SSL_CERT_LOCATION=/absolute/path/to/server.p12
  - export KEYSTORE_PASSWORD=<change-me>
  - java -jar target/solesonic-mcp-server-0.0.1.jar
- Docker Compose (.env example)
  - SSL_PUBLIC_CERT=/your/public/cert
  - SSL_PRIVATE_CERT=/your/private/cert

Notes
- Keep secrets out of source control; use OS env vars or Docker secrets/volumes.
- If both issuer-uri and jwk-set-uri are configured, this server uses the configured JWKS endpoint for validation.
- Web Search is optional; without `tavily.api.key` the Web Search tools will not function.
- Prompt behavior may include dynamic tool injection; no specific configuration is required, but tool feature flags affect what is injected.

## Telemetry (prod-nginx)

| Variable | Purpose |
|---|---|
| `HYPERDX_INGESTION_KEY` | HyperDX team ingestion key, sent as `authorization` with OTLP traces and metrics |
| `OTEL_EXPORTER_OTLP_ENDPOINT` | optional; default `http://otel-collector:4318` (the `solesonic-hyperdx` network) |

See [observability](./observability.md).
