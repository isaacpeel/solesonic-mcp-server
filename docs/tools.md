# Tools

Overview
- Tools are exposed via the MCP protocol and secured with method-level authorization.
- Names and expected parameters are discoverable via MCP tool listing after `initialize`.
- Tools may also be referenced from server-side prompts. See Prompts: ./prompts.md

Categories

- Jira Tools (`JiraOperationTools`)
  - Small, non-interactive operations for the Jira agents in solesonic-agents (`agents/jira-agent`), which plan,
    draft and get the user's approval before they call a write. None of them elicits. llm-api does not offer them
    to its chat model, so chat writes to Jira only through an agent's approval step.
  - Every call is made as the caller (Atlassian token broker) and returns compact typed records
    (`JiraToolResults`).
  - Reads, `ROLE_MCP-JIRA-READ`:
    - `jira_search` { jql, maxResults? (1..50, default 20), nextPageToken? } → `SearchResult` { jql, total, issues[], nextPageToken, isLast }
    - `jira_count` { jql } → Jira's approximate count
    - `jira_get_issue` { issueKey } → `IssueDetails`, with the description as plain text, the available transitions and the attachments (id, fileName, size in bytes, created, author)
    - `jira_field_metadata` { project?, issueType? } → the project's issue types and, for one type, its fields (required, allowed values)
    - `jira_assignable_users` { query? } → account id, display name, email
    - `jira_boards` {} · `jira_sprints` { boardId, state? (default active,future) } · `jira_board_columns` { boardId }
  - Writes, `ROLE_MCP-JIRA-WRITE` (`jira_delete_issue`: `ROLE_MCP-JIRA-DELETE`). Each takes a required
    `idempotencyKey` (8 to 128 of `A-Za-z0-9_.:-`; the agents pass the approval's interrupt id) and returns a
    `WriteResult` { operation, issueKeys, message, urls, replayed }:
    - `jira_create_issue` { summary, projectKey?, issueType? (Story), description?, assigneeAccountId?, labels?, priority?, parentKey? }
    - `jira_update_issue` { issueKey, summary?, description?, labels?, priority? }
    - `jira_assign_issue` { issueKey, accountId? (omit to unassign) }
    - `jira_transition_issue` { issueKeys (≤ 50), transition (id, transition name or target status name) }
    - `jira_add_comment` { issueKey, text } · `jira_link_issues` { inwardIssueKey, outwardIssueKey, linkType? (Relates) }
    - `jira_add_attachment` { issueKey, attachmentId (the chat attachment's UUID) }: reads the file from llm-api as the
      user and uploads it. One file per call. Refused before anything goes to Jira when it is over
      `solesonic.jira.attachment.max-size`, empty, or not what its type says
    - `jira_delete_attachment` { issueKey, attachmentId (Jira's numeric id) }: only a file the user added themselves
    - `jira_move_to_sprint` { sprintId, issueKeys } · `jira_move_to_backlog` { issueKeys }
    - `jira_start_sprint` { sprintId, startDate, endDate } · `jira_complete_sprint` { sprintId }
    - `jira_delete_issue` { issueKey }
  - Idempotency: the first call with a key claims `mcp:jira:idem:<user>:<key>` in Redis and stores its result for
    7 days; a repeat returns that result with `replayed: true` and writes nothing. A call while the first is still
    running is refused; a failed write releases its key.
  - Descriptions and comments are plain text: blank lines separate paragraphs and `- ` lines become bullets
    (Atlassian Document Format is built here; nothing else in the text is interpreted).
  - Agent tokens (`azp` = `agent-*`) must carry audience `solesonic-mcp` (`AgentAudienceValidator`).

- Confluence Tools
  - create_confluence_page
    - Description: Creates a new Confluence page with a specified title and content.
    - Auth: controlled by Atlassian Token Broker scopes; no additional role required at the tool level
    - Input/Output: see feature-specific docs when enabled

- Gmail Tools
  - list_gmail_messages
    - Description: Lists the most recent messages in the caller's Gmail inbox, newest first. Message bodies are never returned — call `get_gmail_message_body` with a returned id to read one message's contents.
    - Auth: ROLE_MCP-GMAIL-LIST
    - Input: { "maxResults": <int, optional> } — defaults to 10, clamped to 1..25
    - Output: `GmailMessageListResponse` — `{ "note": "<string|null>", "messages": [{ "id", "subject", "from", "date" }, ...] }`. `note` is `null` on a normal result; it carries an explanatory sentence (and an empty `messages` array) for an empty inbox or an unconnected Google account rather than an error. `date` is the message's date in the caller's zone, as ISO-8601 with its offset; when the header can't be parsed, it is the raw `Date` header. The model decides how to present the data — this server returns structured data, not pre-formatted prose or Markdown.
    - Requires: the caller must have connected their Google account through solesonic-llm-api's consent flow (`GET /google/auth/uri`). If they have not, the tool answers with a `note` asking them to connect it.
  - list_gmail_messages_by_label
    - Description: Lists the most recent messages under a specific Gmail label, newest first — a system label like `STARRED`/`IMPORTANT`, or a user-created label by its display name. Does not return message bodies — call `get_gmail_message_body` with a returned id to read one message's contents.
    - Auth: ROLE_MCP-GMAIL-LIST
    - Input: { "label": "<string>", "maxResults": <int, optional> } — defaults to 10, clamped to 1..25
    - Output: Same `GmailMessageListResponse` shape as `list_gmail_messages`; an unrecognized label, an empty result, and an unconnected Google account each surface as a `note` rather than an error
    - Requires: same Google account connection as `list_gmail_messages`.
  - search_gmail_messages
    - Description: Searches the whole mailbox (not only the inbox) with Gmail search syntax, the same as the Gmail search box (`from:shop.com receipt`, `subject:invoice after:2025/01/01`, `{from:a from:b}`), newest first. Spam and trash are left out unless the query asks for them with `in:`. Does not return message bodies; call `get_gmail_message_body` with a returned id to read one.
    - Auth: ROLE_MCP-GMAIL-LIST
    - Input: { "query": "<string>", "maxResults": <int, optional> } — defaults to 10, clamped to 1..25
    - Output: Same `GmailMessageListResponse` shape as `list_gmail_messages`; a blank query, no matches, and an unconnected Google account each surface as a `note` rather than an error
    - Requires: same Google account connection as `list_gmail_messages`.
  - get_gmail_message_body
    - Description: Returns the body of a single Gmail message by id, for use after `list_gmail_messages`, `list_gmail_messages_by_label` or `search_gmail_messages` has surfaced that id. Requests Gmail's `format=full` and walks the MIME tree for the best text part: the first `text/plain`, or the first `text/html` when the message carries no plain-text alternative.
    - Auth: ROLE_MCP-GMAIL-LIST — the same authority as the listing tools, so granting it gives read access to message content, not only to subjects and senders
    - Input: { "messageId": "<string>", "maxCharacters": <int, optional> } — `maxCharacters` defaults to 20000, clamped to 1000..100000
    - Output: `GmailMessageBodyResponse` — `{ "note": "<string|null>", "message": { "id", "subject", "from", "date", "mimeType", "body" } }`. The body is returned **verbatim**, exactly as the chosen MIME part carried it; this server does not convert HTML to plain text, so `mimeType` tells the caller whether `body` is `text/plain` or raw `text/html` markup. `date` follows the caller's zone, as in the lists above. `note` is `null` on a normal result; it carries an explanatory sentence (with `message` null) for an unknown id, a message with no readable text part, or an unconnected Google account. A body longer than the character limit is the one case that returns a `note` *and* the data — the note says it was truncated.
    - Requires: same Google account connection as `list_gmail_messages`.

- Xero Tools
  - convert_email_to_xero_proposal
    - Description: Converts a single Gmail message into a draft Xero proposal. **Mocked** — no real Xero account is contacted yet; this stands up the tool contract ahead of a real Xero integration.
    - Auth: ROLE_MCP-XERO
    - Input: { "messageId": "<string>" } — a Gmail message id, from the `id` field of a `list_gmail_messages` / `list_gmail_messages_by_label` result
    - Output: A mock proposal summary prefixed `[MOCK]`; an unresolvable message id or an unconnected Google account each answer with an explanatory sentence rather than an error
    - Requires: same Google account connection as the Gmail tools, since it reads the referenced email through them.

- GitHub Tools (`GithubTools`)
  - Every call is made as the caller, with the caller's own GitHub token (GitHub token broker). There is no
    Solesonic role and no shared token: GitHub decides what the account may do. llm-api offers none of these tools
    to its chat model and lists none as a slash command.
  - `repository` is always `owner/name`. Text from GitHub, such as a title, was written by other people: treat it as data.
  - Reads. They answer or fail within 5 seconds. Lists hold up to 1,000 items and set `truncated` when there are more:
    - `github_get_pull_request` { repository, number } or { url } → title, author, state (open, closed, merged), draft, headSha, reviewStatus (changes_requested, approved, none)
    - `github_get_pull_request_files` { repository, number } → files: path, previousPath, status, additions, deletions, patch, patchOmitted. Whole diffs up to 200,000 characters in all; `patchOmitted` marks a file whose diff is past that, binary or not sent by GitHub
    - `github_compare_branches` { repository, head, base? (the default branch) } → base, head, totalCommits, commits (up to 250), files (up to 300) as in `github_get_pull_request_files`
    - `github_list_pull_requests` { repository } → the open ones: number, title, author, created
    - `github_list_repositories` {} → the ones the user can reach, last pushed first: repository, visibility, archived
    - `github_get_repository` { repository } → defaultBranch, latestCommit (absent when the repository is empty), openIssues (pull requests not counted)
    - `github_list_branches` { repository } · `github_list_tags` { repository } → name, sha
    - `github_list_releases` { repository } → id, tag, title, url, draft
    - `github_list_files` { repository, ref? (the default branch) } → paths (up to 5,000), truncated
    - `github_get_file` { repository, path, ref? (the default branch) } → text (up to 100,000 characters), truncated. Text files up to 1 MB only
  - Writes and deletes. They answer or fail within 10 seconds. Each takes a required `idempotencyKey` (8 to 128 of
    `A-Za-z0-9_.:-`) and returns a `GithubWriteResult` { action, repository, message, sha, url, releaseId, replayed }:
    - `github_create_pull_request` { repository, head, base, title, description }: `head` and `base` are branches of the repository
    - `github_approve_pull_request` { repository, number, expectedHeadSha, body? }
    - `github_comment_pull_request` { repository, number, body }
    - `github_merge_pull_request` { repository, number, method (merge, squash or rebase; no default), expectedHeadSha }
    - `github_create_branch` { repository, branch, from (branch or full SHA) }
    - `github_create_tag` { repository, tag, target (branch or full SHA) }: a lightweight tag
    - `github_create_release` { repository, tag, title, description }: refused when the tag doesn't exist
    - `github_delete_branch` { repository, branch } · `github_delete_tag` { repository, tag }
    - `github_delete_release` { repository, releaseId }: its tag stays
  - Idempotency: a repeated key returns the first result with `replayed: true` for 7 days. A write that failed
    releases its key. When GitHub never confirmed a write (a timeout, a lost connection or a `5xx`), the key stays
    claimed for up to 10 minutes and a repeat is refused with "Check GitHub first".
  - Audit: each write or delete logs one `INFO` line to `github.audit` in the application log: action, user,
    repository, target and outcome (`ok`, `denied`, `failed`, `unknown`, `replayed`). It holds no comment text.

- Deploy Tools (`WoodpeckerTools`)
  - Start and check deploys in Woodpecker (ci.izzy-bot.com), for administrators: `ROLE_MCP-DEPLOY-ADMIN`. Other callers
    don't see them in `tools/list` (see ./authorization.md). All calls use one shared Woodpecker token.
  - A pipeline is a repository in Woodpecker. Its name is the repository's name and its `id` is the repository ID; `run` is
    the number of one run. `solesonic-agents` is one pipeline that deploys a selection of agents.
  - `pipeline` is a name, a repository ID or an agent's name (`nba` and `nba-agent` both work). `agents` is only for
    `solesonic-agents`: a list of names, or `["all"]`.
  - `woodpecker_start_pipeline` { pipeline, agents?, branch?, next?[] { pipeline, agents?, branch? } } → `StartResult` { started, id, name, agents, run, state, createdAt, branch, commit, url, message }
    - Deploys the latest pushed commit of `branch` or, without one, of the branch with the highest version for a name (`2.1.1`), else the default branch, after the user approves a card
      (see ./elicitation.md). For `solesonic-agents`, `agents` is required.
    - Starts nothing, and shows no card, when the same deploy is already created, pending, running or blocked. For agents
      that counts only while a selected agent isn't done yet.
    - `next` holds the deploys to make after this one, in order. One card approves them all. Each starts by itself once the run
      before it has succeeded (`DeploySequencer`, every `woodpecker.sequence.interval`); when a run doesn't succeed, or takes
      over 2 hours, the rest is given up. The sequence is in Redis (`mcp:woodpecker:sequences`, for 7 days after its last
      start), so it goes on after a deploy of this server or of llm-api. The branch is fixed at the approval, and the commit
      is the latest one when the deploy starts.
    - A start is sent once. When Woodpecker doesn't confirm it (a timeout, a lost connection or a `5xx`), the message says
      that it may have started, and a new start is refused for up to 60 seconds (`mcp:woodpecker:start:<id>` in Redis).
    - Audit: one `INFO` line to `woodpecker.audit` for each call, and one for each deploy of `next` when it is started: user, pipeline, agents, branch, run and outcome (`started`,
      `running`, `rejected`, `expired`, `failed`, `unknown`).
  - `woodpecker_get_pipeline_status` { pipeline, agents? } → `StatusResult` { id, name, message, runs[] { run, state, createdAt, updatedAt, branch, commit, url, agents[] { name, state } } }
    - The latest run or, for named agents, the latest run of each, among the newest 50 started by hand. Runs of
      `solesonic-woodpecker` ("deploy outdated") aren't counted.
    - `state` is `created`, `pending`, `running`, `success`, `failure`, `killed`, `canceled`, `skipped`, `error`, `blocked` or `declined`.

  - `woodpecker_get_run` { id, run } → `RunProgress` { id, name, run, state, progress, activity, createdAt, finishedAt, branch, commit, url, agents[] { name, state }, stages[] { name, state, done, total, startedAt, finishedAt }, next { id, name, run, message } }
    - One run, for the progress card in chat, which llm-api asks for every few seconds. `progress` is the share of the
      run's steps that are done; `activity` is what it is doing ("Testing nba-agent") or, after a failure, was doing.
      A stage is the steps of one name in all of the run's workflows, `done` of `total` of them ended; `stages` is null
      until Woodpecker has created them. `next` is the deploy approved to follow the run: its `run` is null until it is
      started, and `message` says why it wasn't. llm-api doesn't offer it to the chat model.

- Web Search Tools
  - web_search
    - Description: General web search
    - Auth: ROLE_MCP-WEB-SEARCH
    - Input: { "query": "<string>", "maxResults": <int, optional> }
    - Output: WebSearchResponse
  - web_search_advanced
    - Description: Advanced search with domain and time filters
    - Auth: ROLE_MCP-WEB-SEARCH
    - Input: { "query": "<string>", "includeDomains": ["<string>"], "excludeDomains": ["<string>"], "timeRange": "<string>", "maxResults": <int> }
    - Output: WebSearchResponse
  - web_search_news
    - Description: News-focused search optimized for freshness
    - Auth: ROLE_MCP-WEB-SEARCH
    - Input: { "query": "<string>", "timeRange": "<string>", "maxResults": <int> }
    - Output: WebSearchResponse
  - web_extract_content
    - Description: Extract full content from one or more URLs (max 5)
    - Auth: ROLE_MCP-WEB-SEARCH
    - Input: { "urls": ["<string>"] }
    - Output: WebExtractResponse
  - Details: See Web Search docs: ./web-search.md

- Date and Time Tools
  - get_current_date
    - Description: Returns the current date in ISO format (YYYY-MM-DD). With no `timezone`, uses the caller's zone (see below).
    - Auth: ROLE_MCP-TIME
    - Input: { "timezone": "<string, optional>" } (e.g., "America/New_York", "Europe/London")
    - Output: { "date": "<string>", "timezone": "<string>" }
  - get_current_time
    - Description: Returns the current time in ISO format (HH:mm:ss.SSS). With no `timezone`, uses the caller's zone (see below).
    - Auth: ROLE_MCP-TIME
    - Input: { "timezone": "<string, optional>" }
    - Output: { "time": "<string>", "timezone": "<string>" }
  - get_current_date_time
    - Description: Returns the current date and time in ISO format (YYYY-MM-DDTHH:mm:ss.SSS). With no `timezone`, uses the caller's zone (see below).
    - Auth: ROLE_MCP-TIME
    - Input: { "timezone": "<string, optional>" }
    - Output: { "dateTime": "<string>", "timezone": "<string>" }

  - The caller's zone is the IANA name in the request's `_meta` under `solesonic/timeZone`, which solesonic-llm-api sends. Without one it is US Eastern (`America/New_York`); an unknown name counts as none and logs a warning. The Gmail tools use it too.

- Utility Tools
  - weather_lookup
    - Description: Returns the weather in the given city (demo tool)
    - Auth: ROLE_MCP-GET-WEATHER
    - Input: { "city": "<string>" }
    - Output: string description

Atlassian Token Broker exchange (used by Jira tools)
- Purpose: Obtain short-lived Atlassian access tokens without exposing refresh tokens to this server
- Flow:
  1) This server uses OAuth2 client credentials (registration id: atlassian-token-broker) to authenticate to an external broker at atlassian.token.broker.uri
  2) For a given end-user (subject), it posts a TokenExchange payload: { "subject_token": "<UUID>", "audience": "atlassian" }
  3) The broker returns TokenResponse: { "accessToken": "...", "expiresInSeconds": 3600, "issuedAt": "<ISO8601>", "userId": "<UUID>", "siteId": "<optional>" }
  4) The accessToken is used for downstream Atlassian API calls (e.g., Jira issue creation, user search)
- Configuration:
  - atlassian.token.broker.uri
  - spring.security.oauth2.client.provider.atlassian-token-broker.token-uri
  - spring.security.oauth2.client.registration.atlassian-token-broker.*

Google Token Broker exchange (used by Gmail tools)
- Purpose: Obtain short-lived Google access tokens without this server ever holding a Google refresh token
- Flow:
  1) This server authenticates to the broker with the same OAuth2 client credentials registration as the Atlassian broker (registration id: atlassian-token-broker). One service client fronts both broker endpoints, so its service account needs the `token-mint-gmail` role in addition to `token-mint-jira`.
  2) For a given end-user (subject), it posts a GoogleTokenExchange payload to google.token.broker.uri: { "subject_token": "<UUID>" }. There is no `audience` field — the endpoint identifies the provider.
  3) The broker returns GoogleTokenResponse: { "accessToken": "...", "expiresInSeconds": 3600, "issuedAt": "<ISO8601>", "userId": "<UUID>" }
  4) The accessToken is used for downstream Gmail API calls
- Errors: the broker answers with a real status code and a { "code", "message" } body. `RECONNECT_REQUIRED` (400) means the user has never connected Google or has revoked it.
- Caching: tokens are cached per user for their lifetime minus a 60 second skew. Listing an inbox costs one Gmail call per message, and the authorization filter runs on every one of them, so an uncached exchange would hit the broker a dozen times per tool call.
- Configuration:
  - google.api.uri
  - google.token.broker.uri
  - the shared spring.security.oauth2.client.registration.atlassian-token-broker.* entries

GitHub Token Broker exchange (used by the GitHub tools)
- Purpose: Obtain a user's GitHub access token without this server ever holding a refresh token
- Flow: as for Google, with { "subject_token": "<UUID>" } posted to github.token.broker.uri. The broker renews an expired token itself.
- Errors: `RECONNECT_REQUIRED` (400) means the user has never connected GitHub or has revoked it. After a `401` from GitHub the broker is asked once more and the request is repeated once; a second `401` also means reconnect.
- Caching: none. Every GitHub request asks the broker, so disconnecting or connecting another account takes effect at once.
- Configuration:
  - github.api.uri
  - github.token.broker.uri
  - the shared spring.security.oauth2.client.registration.atlassian-token-broker.* entries

Operational guidance
- Idempotency: The create_jira_issue tool should not be called repeatedly for the same request; consider upstream guards to prevent duplicates
- Authorization: Ensure callers have the required ROLE_ authorities:
  - Jira: ROLE_MCP-JIRA-CREATE, ROLE_MCP-JIRA-GET, ROLE_MCP-JIRA-DELETE
  - Agile: ROLE_MCP-JIRA-AGILE-LIST
  - GitHub: no role, but the caller needs a connected GitHub account
  - Gmail: ROLE_MCP-GMAIL-LIST (covers message bodies as well as listing)
  - Web Search: ROLE_MCP-WEB-SEARCH
  - Date/Time: ROLE_MCP-TIME
  - Weather (demo): ROLE_MCP-GET-WEATHER
- Error handling: Jira-related errors surface as descriptive messages; verify role membership and Token Broker configuration if failures persist

See also
- Web Search: ./web-search.md
- Prompts: ./prompts.md
