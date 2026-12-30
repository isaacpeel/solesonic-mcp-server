package com.solesonic.mcp.service.github;

import com.solesonic.mcp.config.JacksonConfig;
import com.solesonic.mcp.config.github.GithubClientConfig;
import com.solesonic.mcp.config.github.GithubErrorResponseFilter;
import com.solesonic.mcp.exception.McpToolFailureException;
import com.solesonic.mcp.exception.github.GithubFailureException;
import com.solesonic.mcp.exception.github.GithubFailureException.Outcome;
import com.solesonic.mcp.security.github.GithubRequestAuthorizationFilter;
import com.solesonic.mcp.security.identity.CallerIdentity;
import com.solesonic.model.github.GithubToolResults.CommitSummary;
import com.solesonic.model.github.GithubToolResults.Comparison;
import com.solesonic.model.github.GithubToolResults.FileList;
import com.solesonic.model.github.GithubToolResults.FileText;
import com.solesonic.model.github.GithubToolResults.GithubWriteResult;
import com.solesonic.model.github.GithubToolResults.PullRequestDetails;
import com.solesonic.model.github.GithubToolResults.PullRequestFile;
import com.solesonic.model.github.GithubToolResults.PullRequestFiles;
import com.solesonic.model.github.GithubToolResults.PullRequestList;
import com.solesonic.model.github.GithubToolResults.RefSummary;
import com.solesonic.model.github.GithubToolResults.RepositoryList;
import com.solesonic.model.github.GithubToolResults.RepositoryState;
import com.solesonic.model.github.GithubToolResults.RepositorySummary;
import com.solesonic.service.github.GithubService;
import com.solesonic.service.github.GithubTokenBrokerService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.reactive.MockClientHttpRequest;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeStrategies;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.ConnectException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GithubServiceTest {

    private static final CallerIdentity CALLER = new CallerIdentity(UUID.randomUUID());
    private static final String REPOSITORY = "octo/app";
    private static final String REPO = "/repos/octo/app";
    private static final String SHA = "0123456789abcdef0123456789abcdef01234567";
    private static final Duration SHORT = Duration.ofMillis(300);

    private final JsonMapper jsonMapper = new JacksonConfig().jsonMapper();
    private final GithubTokenBrokerService broker = mock(GithubTokenBrokerService.class);
    private final Map<String, Supplier<Mono<ClientResponse>>> routes = new HashMap<>();
    private final List<String> requests = Collections.synchronizedList(new ArrayList<>());
    private final Map<String, String> bodies = new HashMap<>();

    @BeforeEach
    void connectGithub() {
        when(broker.accessToken(any())).thenReturn(Mono.just("token"));
    }

    private GithubService service(Duration limit) {
        GithubClientConfig config = new GithubClientConfig("https://api.github.test",
                new GithubRequestAuthorizationFilter(broker), new GithubErrorResponseFilter(jsonMapper));

        return new GithubService(config.clientBuilder(jsonMapper).exchangeFunction(this::answer).build(), limit, limit);
    }

    private GithubService service() {
        return service(Duration.ofSeconds(5));
    }

    private Mono<ClientResponse> answer(ClientRequest request) {
        String query = request.url().getRawQuery();
        String key = request.method() + " " + request.url().getRawPath() + (query == null ? "" : "?" + query);
        requests.add(key);

        MockClientHttpRequest written = new MockClientHttpRequest(request.method(), request.url());
        request.writeTo(written, ExchangeStrategies.builder()
                .codecs(codecs -> codecs.defaultCodecs().jacksonJsonEncoder(
                        new org.springframework.http.codec.json.JacksonJsonEncoder(jsonMapper)))
                .build()).block();
        if (request.method() != org.springframework.http.HttpMethod.GET) {
            bodies.put(key, written.getBodyAsString().defaultIfEmpty("").block());
        }

        Supplier<Mono<ClientResponse>> route = routes.get(key);
        return route == null ? Mono.error(new AssertionError("Unexpected request: " + key)) : route.get();
    }

    private static ClientResponse response(int status, String body, String... headers) {
        ClientResponse.Builder builder = ClientResponse.create(HttpStatusCode.valueOf(status))
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
        for (int index = 0; index < headers.length; index += 2) {
            builder.header(headers[index], headers[index + 1]);
        }
        return builder.body(body).build();
    }

    private void on(String request, int status, String body, String... headers) {
        routes.put(request, () -> Mono.just(response(status, body, headers)));
    }

    private void failOn(String request, Exception failure) {
        routes.put(request, () -> Mono.error(new WebClientRequestException(failure,
                org.springframework.http.HttpMethod.GET, java.net.URI.create("https://api.github.test"), new HttpHeaders())));
    }

    private static GithubFailureException failure(Executable call) {
        return assertThrows(GithubFailureException.class, call);
    }

    // --- pull requests -------------------------------------------------------------------------------------

    private void pullRequest(String extra, String reviews) {
        on("GET " + REPO + "/pulls/12", 200, """
                {"number":12,"title":"Fix login","user":{"login":"ada"},"state":"open","draft":false,
                 "head":{"sha":"%s","ref":"fix"}%s}""".formatted(SHA, extra));
        on("GET " + REPO + "/pulls/12/reviews?per_page=100&page=1", 200, reviews);
    }

    private static String review(String login, String state) {
        return "{\"user\":{\"login\":\"%s\"},\"state\":\"%s\"}".formatted(login, state);
    }

    @Test
    void pullRequest_byNumberAndByUrl_giveTheSame() {
        pullRequest("", "[]");

        PullRequestDetails byNumber = service().pullRequest(CALLER, REPOSITORY, 12, null);

        assertEquals(new PullRequestDetails(REPOSITORY, 12, "Fix login", "ada", "open", false, SHA, "none"), byNumber);
        assertEquals(byNumber, service().pullRequest(CALLER, null, null, "https://github.com/octo/app/pull/12"));
        assertEquals(byNumber, service().pullRequest(CALLER, null, null, "https://github.com/octo/app/pull/12/files#x"));
    }

    @Test
    void pullRequest_reportsMerged() {
        pullRequest(",\"merged\":true", "[]");

        assertEquals("merged", service().pullRequest(CALLER, REPOSITORY, 12, null).state());
    }

    @Test
    void reviewStatus_usesEachReviewersLatestVerdict() {
        assertEquals("approved", statusOf(review("bo", "CHANGES_REQUESTED"), review("bo", "APPROVED"), review("bo", "COMMENTED")));
        assertEquals("changes_requested", statusOf(review("bo", "APPROVED"), review("cy", "CHANGES_REQUESTED")));
        assertEquals("changes_requested", statusOf(review("bo", "APPROVED"), review("bo", "CHANGES_REQUESTED")));
        assertEquals("none", statusOf(review("bo", "COMMENTED")));
        assertEquals("none", statusOf(review("bo", "DISMISSED")));
        assertEquals("approved", statusOf("{\"user\":null,\"state\":\"APPROVED\"}"));
    }

    private String statusOf(String... reviews) {
        pullRequest("", "[" + String.join(",", reviews) + "]");
        return service().pullRequest(CALLER, REPOSITORY, 12, null).reviewStatus();
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://example.com/octo/app/pull/12", "https://github.com/octo/../pull/12",
            "https://github.com/octo/app/issues/12", "https://github.com.evil.test/octo/app/pull/12"})
    void pullRequest_refusesAnyOtherUrl(String url) {
        assertThrows(McpToolFailureException.class, () -> service().pullRequest(CALLER, null, null, url));
        assertTrue(requests.isEmpty());
    }

    private static String pulls(int from, int count) {
        return IntStream.range(from, from + count)
                .mapToObj(number -> "{\"number\":%d,\"title\":\"PR\",\"user\":{\"login\":\"ada\"},\"created_at\":\"2026-12-01T00:00:00Z\"}".formatted(number))
                .collect(Collectors.joining(",", "[", "]"));
    }

    private static final String NEXT = "<https://api.github.test/next>; rel=\"next\", <https://api.github.test/last>; rel=\"last\"";

    @Test
    void openPullRequests_followsPages() {
        on("GET " + REPO + "/pulls?state=open&per_page=100&page=1", 200, pulls(1, 100), "Link", NEXT);
        on("GET " + REPO + "/pulls?state=open&per_page=100&page=2", 200, pulls(101, 3));

        PullRequestList list = service().openPullRequests(CALLER, REPOSITORY);

        assertEquals(103, list.pullRequests().size());
        assertEquals("2026-12-01T00:00:00Z", list.pullRequests().getLast().created());
        assertFalse(list.truncated());
    }

    @Test
    void openPullRequests_stopsAtAThousand_andSaysSo() {
        for (int page = 1; page <= 10; page++) {
            on("GET " + REPO + "/pulls?state=open&per_page=100&page=" + page, 200, pulls(page * 100, 100), "Link", NEXT);
        }

        PullRequestList list = service().openPullRequests(CALLER, REPOSITORY);

        assertEquals(1000, list.pullRequests().size());
        assertTrue(list.truncated());
    }

    // --- files ---------------------------------------------------------------------------------------------

    private static String contents(byte[] bytes) {
        return "{\"type\":\"file\",\"encoding\":\"base64\",\"content\":\"%s\"}".formatted(
                Base64.getMimeEncoder(60, new byte[]{'\n'}).encodeToString(bytes).replace("\n", "\\n"));
    }

    @Test
    void files_areTheFilesOfTheDefaultBranchOrOfTheRef() {
        String tree = """
                {"truncated":false,"tree":[{"path":"docs","type":"tree"},{"path":"docs/a b.md","type":"blob"},
                 {"path":"lib","type":"commit"},{"path":"README.md","type":"blob"}]}""";
        on("GET " + REPO + "/git/trees/HEAD?recursive=1", 200, tree);
        on("GET " + REPO + "/git/trees/feature/x?recursive=1", 200, tree);

        List<String> paths = List.of("docs/a b.md", "README.md");
        assertEquals(new FileList(REPOSITORY, null, paths, false), service().files(CALLER, REPOSITORY, null));
        assertEquals(new FileList(REPOSITORY, "feature/x", paths, false), service().files(CALLER, REPOSITORY, "feature/x"));
    }

    @Test
    void file_isItsText_cutAtTheLimit() {
        on("GET " + REPO + "/contents/docs/a%20b.md", 200, contents("Grüße, how it works and what it needs to run on a host".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        on("GET " + REPO + "/contents/big.txt?ref=2.1.0", 200, contents("x".repeat(100_001).getBytes()));

        assertEquals(new FileText(REPOSITORY, null, "docs/a b.md", "Grüße, how it works and what it needs to run on a host", false),
                service().file(CALLER, REPOSITORY, "docs/a b.md", null));

        FileText big = service().file(CALLER, REPOSITORY, "big.txt", "2.1.0");
        assertEquals(100_000, big.text().length());
        assertTrue(big.truncated());
    }

    @Test
    void file_saysWhyItCannotBeRead() {
        on("GET " + REPO + "/contents/docs", 200, "[{\"type\":\"file\"}]");
        on("GET " + REPO + "/contents/huge", 200, "{\"type\":\"file\",\"encoding\":\"none\",\"content\":\"\"}");
        on("GET " + REPO + "/contents/logo.png", 200, contents(new byte[]{1, 0, 2}));

        assertTrue(failure(() -> service().file(CALLER, REPOSITORY, "docs", null)).getMessage().contains("isn't a file"));
        assertTrue(failure(() -> service().file(CALLER, REPOSITORY, "huge", null)).getMessage().contains("too large"));
        assertTrue(failure(() -> service().file(CALLER, REPOSITORY, "logo.png", null)).getMessage().contains("isn't text"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "/etc", "docs/", "a//b", "..", "../x", "docs/../../x", "./a", "a\nb"})
    void file_refusesAPathThatLeavesTheRepository(String path) {
        assertThrows(McpToolFailureException.class, () -> service().file(CALLER, REPOSITORY, path, null));
        assertTrue(requests.isEmpty());
    }

    // --- the user's repositories ---------------------------------------------------------------------------

    private static final String REPOSITORIES = "GET /user/repos?sort=pushed&per_page=100&page=";

    private static String repositories(int count) {
        return IntStream.range(0, count)
                .mapToObj(index -> "{\"full_name\":\"octo/app%d\",\"visibility\":\"private\",\"default_branch\":\"main\"}".formatted(index))
                .collect(Collectors.joining(",", "[", "]"));
    }

    @Test
    void repositories_areTheOnesTheUserCanReach() {
        on(REPOSITORIES + 1, 200, """
                [{"full_name":"octo/app","visibility":"private","archived":false},
                 {"full_name":"acme/old","visibility":"public","archived":true}]""");

        assertEquals(new RepositoryList(List.of(new RepositorySummary("octo/app", "private", false),
                new RepositorySummary("acme/old", "public", true)), false), service().repositories(CALLER));
    }

    @Test
    void repositories_stopAtAThousand_andSaySo() {
        for (int page = 1; page <= 10; page++) {
            on(REPOSITORIES + page, 200, repositories(100), "Link", NEXT);
        }

        RepositoryList list = service().repositories(CALLER);

        assertEquals(1000, list.repositories().size());
        assertTrue(list.truncated());
    }

    // --- changed files -------------------------------------------------------------------------------------

    private static final String FILES = "GET " + REPO + "/pulls/12/files?per_page=100&page=";

    private static String file(String name, String patch) {
        return "{\"filename\":\"%s\",\"status\":\"modified\",\"additions\":2,\"deletions\":1%s}"
                .formatted(name, patch == null ? "" : ",\"patch\":\"" + patch + "\"");
    }

    @Test
    void pullRequestFiles_giveEachDiff_andSayWhichIsMissing() {
        on(FILES + 1, 200, "[" + file("a.py", "@@ -1 +1 @@") + "," + file("logo.png", null) + """
                ,{"filename":"new.py","previous_filename":"old.py","status":"renamed","additions":0,"deletions":0}]""");

        PullRequestFiles files = service().pullRequestFiles(CALLER, REPOSITORY, 12);

        assertEquals(List.of(
                new PullRequestFile("a.py", null, "modified", 2, 1, "@@ -1 +1 @@", false),
                new PullRequestFile("logo.png", null, "modified", 2, 1, null, true),
                new PullRequestFile("new.py", "old.py", "renamed", 0, 0, null, true)), files.files());
        assertEquals(REPOSITORY, files.repository());
        assertEquals(12, files.number());
        assertFalse(files.truncated());
    }

    /** A diff is never cut in the middle, and none is read after the first that doesn't fit. */
    @Test
    void pullRequestFiles_stopAtTheSizeLimit() {
        on(FILES + 1, 200, "[" + file("full.py", "x".repeat(199_990)) + "," + file("fits.py", "y".repeat(10)) + ","
                + file("over.py", "z") + "," + file("later.py", "") + "]");

        List<PullRequestFile> files = service().pullRequestFiles(CALLER, REPOSITORY, 12).files();

        assertEquals(List.of(false, false, true, true), files.stream().map(PullRequestFile::patchOmitted).toList());
        assertEquals(200_000, files.stream().filter(found -> found.patch() != null).mapToInt(found -> found.patch().length()).sum());
    }

    @Test
    void pullRequestFiles_stopAtAThousand_andSaySo() {
        String page = IntStream.range(0, 100).mapToObj(index -> file("f" + index, "+x")).collect(Collectors.joining(",", "[", "]"));
        for (int number = 1; number <= 10; number++) {
            on(FILES + number, 200, page, "Link", NEXT);
        }

        PullRequestFiles files = service().pullRequestFiles(CALLER, REPOSITORY, 12);

        assertEquals(1000, files.files().size());
        assertTrue(files.truncated());
    }

    @Test
    void pullRequestFiles_deniedOrTooSlow() {
        on(FILES + 1, 404, "{\"message\":\"Not Found\"}");
        assertTrue(failure(() -> service().pullRequestFiles(CALLER, REPOSITORY, 12)).getMessage()
                .startsWith("Permission denied or not found:"));

        routes.put(FILES + 1, Mono::never);
        assertEquals("The request to GitHub timed out. Try again.",
                failure(() -> service(SHORT).pullRequestFiles(CALLER, REPOSITORY, 12)).getMessage());

        assertThrows(McpToolFailureException.class, () -> service().pullRequestFiles(CALLER, REPOSITORY, 0));
    }

    // --- a branch's changes --------------------------------------------------------------------------------

    private static final String COMPARED = """
            {"total_commits":3,"commits":[{"sha":"%s","commit":{"message":"Fix it\\n\\nDetails","author":{"name":"Ada","date":"2026-12-01T00:00:00Z"}}}],
             "files":[%s]}""";

    @Test
    void compare_givesWholeMessagesAndDiffs() {
        on("GET " + REPO + "/compare/main...feature%2Fx", 200, COMPARED.formatted(SHA, file("a.py", "+a") + "," + file("b.png", null)));

        Comparison comparison = service().compare(CALLER, REPOSITORY, "main", "feature/x");

        assertEquals(new Comparison(REPOSITORY, "main", "feature/x", 3,
                List.of(new CommitSummary(SHA, "Fix it\n\nDetails", "Ada", "2026-12-01T00:00:00Z")),
                List.of(new PullRequestFile("a.py", null, "modified", 2, 1, "+a", false),
                        new PullRequestFile("b.png", null, "modified", 2, 1, null, true)), false), comparison);
    }

    @Test
    void compare_withoutABase_usesTheDefaultBranch() {
        on("GET " + REPO, 200, "{\"default_branch\":\"trunk\"}");
        on("GET " + REPO + "/compare/trunk...2.1.0", 200, "{\"total_commits\":0,\"commits\":[],\"files\":[]}");

        assertEquals("trunk", service().compare(CALLER, REPOSITORY, null, "2.1.0").base());
    }

    @Test
    void compare_atGithubsLimitOfFiles_saysThatThereMayBeMore() {
        String files = IntStream.range(0, 300).mapToObj(index -> file("f" + index, "+a")).collect(Collectors.joining(","));
        on("GET " + REPO + "/compare/main...x", 200, COMPARED.formatted(SHA, files));

        assertTrue(service().compare(CALLER, REPOSITORY, "main", "x").truncated());
        assertThrows(McpToolFailureException.class, () -> service().compare(CALLER, REPOSITORY, "main", "../x"));
        assertThrows(McpToolFailureException.class, () -> service().compare(CALLER, REPOSITORY, "a..b", "x"));
    }

    // --- repository, branches, tags, releases --------------------------------------------------------------

    private static final String OPEN_ISSUES = "GET /search/issues?q=repo%3Aocto%2Fapp%20is%3Aissue%20is%3Aopen&per_page=1";

    @Test
    void repository_givesBranchCommitAndIssuesWithoutPullRequests() {
        on("GET " + REPO, 200, "{\"default_branch\":\"release/2\",\"open_issues_count\":9}");
        on("GET " + REPO + "/commits?sha=release%2F2&per_page=1", 200, """
                [{"sha":"%s","commit":{"message":"Fix it\\n\\nDetails","author":{"name":"Ada","date":"2026-12-01T00:00:00Z"}}}]
                """.formatted(SHA));
        on(OPEN_ISSUES, 200, "{\"total_count\":4,\"items\":[]}");

        RepositoryState state = service().repository(CALLER, REPOSITORY);

        assertEquals("release/2", state.defaultBranch());
        assertEquals(SHA, state.latestCommit().sha());
        assertEquals("Fix it", state.latestCommit().message());
        assertEquals(4, state.openIssues());
    }

    @Test
    void repository_withoutCommits_hasNoLatestCommit() {
        on("GET " + REPO, 200, "{\"default_branch\":\"main\"}");
        on("GET " + REPO + "/commits?sha=main&per_page=1", 409, "{\"message\":\"Git Repository is empty.\"}");
        on(OPEN_ISSUES, 200, "{\"total_count\":0}");

        assertNull(service().repository(CALLER, REPOSITORY).latestCommit());
    }

    @Test
    void branchesTagsAndReleases() {
        String ref = "[{\"name\":\"feature/x\",\"commit\":{\"sha\":\"" + SHA + "\"}}]";
        on("GET " + REPO + "/branches?per_page=100&page=1", 200, ref);
        on("GET " + REPO + "/tags?per_page=100&page=1", 200, ref);
        on("GET " + REPO + "/releases?per_page=100&page=1", 200,
                "[{\"id\":7,\"tag_name\":\"v1\",\"name\":\"One\",\"html_url\":\"https://github.com/r\",\"draft\":true}]");

        assertEquals(List.of(new RefSummary("feature/x", SHA)), service().branches(CALLER, REPOSITORY).refs());
        assertEquals(List.of(new RefSummary("feature/x", SHA)), service().tags(CALLER, REPOSITORY).refs());
        assertEquals(7L, service().releases(CALLER, REPOSITORY).releases().getFirst().id());
        assertTrue(service().releases(CALLER, REPOSITORY).releases().getFirst().draft());
    }

    // --- writes --------------------------------------------------------------------------------------------

    private static final String REVIEWS = "POST " + REPO + "/pulls/12/reviews";
    private static final String MERGE = "PUT " + REPO + "/pulls/12/merge";
    private static final String REFS = "POST " + REPO + "/git/refs";

    @Test
    void createPullRequest_sendsBothBranchesAndTheText() {
        String pulls = "POST " + REPO + "/pulls";
        on(pulls, 201, "{\"number\":13,\"html_url\":\"https://github.com/octo/app/pull/13\"}");

        GithubWriteResult result = service().createPullRequest(CALLER, REPOSITORY, "feature/x", "main", "Add x", "Notes");

        assertEquals("{\"title\":\"Add x\",\"head\":\"feature/x\",\"base\":\"main\",\"body\":\"Notes\"}", bodies.get(pulls));
        assertEquals("Created pull request #13 from feature/x into main", result.message());
        assertEquals("https://github.com/octo/app/pull/13", result.url());
    }

    @Test
    void createPullRequest_thatExistsAlready_saysSo() {
        on("POST " + REPO + "/pulls", 422, """
                {"message":"Validation Failed","errors":[{"resource":"PullRequest","code":"custom",
                 "message":"A pull request already exists for octo:x."}]}""");

        GithubFailureException refused = failure(
                () -> service().createPullRequest(CALLER, REPOSITORY, "x", "main", "Add x", "Notes"));

        assertTrue(refused.getMessage().contains("A pull request already exists for octo:x."));
        assertEquals(Outcome.FAILED, refused.outcome());
    }

    @Test
    void approve_isTiedToTheCommit() {
        on(REVIEWS, 200, "{\"html_url\":\"https://github.com/review\"}");

        GithubWriteResult result = service().approve(CALLER, REPOSITORY, 12, SHA, " ");

        assertEquals("{\"commit_id\":\"" + SHA + "\",\"event\":\"APPROVE\"}", bodies.get(REVIEWS));
        assertEquals("https://github.com/review", result.url());
        assertFalse(result.replayed());
    }

    @Test
    void comment_postsACommentReview() {
        on(REVIEWS, 200, "{\"html_url\":\"https://github.com/review\"}");

        service().comment(CALLER, REPOSITORY, 12, "Looks fine");

        assertEquals("{\"event\":\"COMMENT\",\"body\":\"Looks fine\"}", bodies.get(REVIEWS));
    }

    @ParameterizedTest
    @ValueSource(strings = {"merge", "squash", "rebase"})
    void merge_sendsTheMethodAndTheExpectedHead(String method) {
        on(MERGE, 200, "{\"sha\":\"abc\",\"merged\":true}");

        assertEquals("abc", service().merge(CALLER, REPOSITORY, 12, method, SHA).sha());
        assertEquals("{\"merge_method\":\"" + method + "\",\"sha\":\"" + SHA + "\"}", bodies.get(MERGE));
    }

    @Test
    void merge_needsAMethodAndAFullSha() {
        assertThrows(McpToolFailureException.class, () -> service().merge(CALLER, REPOSITORY, 12, null, SHA));
        assertThrows(McpToolFailureException.class, () -> service().merge(CALLER, REPOSITORY, 12, "octopus", SHA));
        assertThrows(McpToolFailureException.class, () -> service().merge(CALLER, REPOSITORY, 12, "merge", "abc123"));
        assertThrows(McpToolFailureException.class, () -> service().merge(CALLER, REPOSITORY, 12, "merge", null));
        assertTrue(requests.isEmpty());
    }

    @Test
    void createBranch_fromABranchWithSlashes_orFromACommit() {
        on("GET " + REPO + "/git/ref/heads/release/2%25", 200, "{\"object\":{\"sha\":\"" + SHA + "\"}}");
        on(REFS, 201, "{\"object\":{\"sha\":\"" + SHA + "\"}}");
        String expected = "{\"ref\":\"refs/heads/feature/x\",\"sha\":\"" + SHA + "\"}";

        assertEquals(SHA, service().createBranch(CALLER, REPOSITORY, "feature/x", "release/2%").sha());
        assertEquals(expected, bodies.remove(REFS));

        requests.clear();
        service().createBranch(CALLER, REPOSITORY, "feature/x", SHA);
        assertEquals(expected, bodies.get(REFS));
        assertEquals(List.of(REFS), requests);
    }

    @Test
    void createTag_isLightweight() {
        on(REFS, 201, "{\"object\":{\"sha\":\"" + SHA + "\"}}");

        service().createTag(CALLER, REPOSITORY, "v1", SHA);

        assertEquals("{\"ref\":\"refs/tags/v1\",\"sha\":\"" + SHA + "\"}", bodies.get(REFS));
    }

    @Test
    void createRelease_forAnExistingTag() {
        on("GET " + REPO + "/git/ref/tags/v1", 200, "{\"object\":{\"sha\":\"" + SHA + "\"}}");
        on("POST " + REPO + "/releases", 201, "{\"id\":7,\"html_url\":\"https://github.com/r\"}");

        GithubWriteResult result = service().createRelease(CALLER, REPOSITORY, "v1", "One", "Notes");

        assertEquals("https://github.com/r", result.url());
        assertEquals(7L, result.releaseId());
        assertEquals("{\"tag_name\":\"v1\",\"name\":\"One\",\"body\":\"Notes\"}", bodies.get("POST " + REPO + "/releases"));
    }

    @Test
    void createRelease_forAMissingTag_createsNothing() {
        on("GET " + REPO + "/git/ref/tags/v1", 404, "{\"message\":\"Not Found\"}");

        GithubFailureException refused = failure(() -> service().createRelease(CALLER, REPOSITORY, "v1", "One", "Notes"));

        assertTrue(refused.getMessage().contains("Create the tag first. Nothing was changed."));
        assertEquals(Outcome.FAILED, refused.outcome());
        assertEquals(1, requests.size());
    }

    @Test
    void deletes() {
        on("DELETE " + REPO + "/git/refs/heads/feature/x", 204, "");
        on("DELETE " + REPO + "/git/refs/tags/v1", 204, "");
        on("DELETE " + REPO + "/releases/7", 204, "");

        assertEquals("Deleted branch feature/x", service().deleteBranch(CALLER, REPOSITORY, "feature/x").message());
        assertEquals("Deleted tag v1", service().deleteTag(CALLER, REPOSITORY, "v1").message());
        assertEquals(7L, service().deleteRelease(CALLER, REPOSITORY, 7L).releaseId());
    }

    @ParameterizedTest
    @ValueSource(strings = {"../tags/v1", "a/../../x", "a//b", "/a", "a/", "a b", "a\nb", "a/.b", ".", "..", "", "a?x", "a:b", "-a",
            "x\u2028/../../y", "x\u2029/../../y", "x\u0085/../../y"})
    void aRefThatCouldReachAnotherPath_isRefused(String ref) {
        assertThrows(McpToolFailureException.class, () -> service().deleteBranch(CALLER, REPOSITORY, ref));
        assertTrue(requests.isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"app", "octo/app/x", "octo/..", "octo/.", "../app", "octo/a b", "octo/app?x", "", "octo/app\n"})
    void aRepositoryThatIsNotOwnerAndName_isRefused(String repository) {
        assertThrows(McpToolFailureException.class, () -> service().branches(CALLER, repository));
        assertTrue(requests.isEmpty());
    }

    // --- messages ------------------------------------------------------------------------------------------

    @Test
    void notConnected() {
        when(broker.accessToken(any())).thenReturn(Mono.error(GithubFailureException.notConnected()));

        GithubFailureException read = failure(() -> service().branches(CALLER, REPOSITORY));
        GithubFailureException write = failure(() -> service().merge(CALLER, REPOSITORY, 12, "merge", SHA));

        assertEquals("Your GitHub account isn't connected. Connect it in Solesonic settings.", read.getMessage());
        assertEquals(read.getMessage(), write.getMessage());
        assertEquals(Outcome.DENIED, write.outcome());
        assertTrue(requests.isEmpty());
    }

    @Test
    void aSecond401_meansReconnect() {
        on(MERGE, 401, "{\"message\":\"Bad credentials\"}");

        GithubFailureException refused = failure(() -> service().merge(CALLER, REPOSITORY, 12, "merge", SHA));

        assertTrue(refused.getMessage().startsWith("Your GitHub account isn't connected."));
        assertEquals(Outcome.DENIED, refused.outcome());
        assertEquals(List.of(MERGE, MERGE), requests);
    }

    @Test
    void notFound_doesNotSayWhetherTheRepositoryExists() {
        on("GET " + REPO + "/branches?per_page=100&page=1", 404, "{\"message\":\"Not Found\"}");

        GithubFailureException refused = failure(() -> service().branches(CALLER, REPOSITORY));

        assertTrue(refused.getMessage().startsWith("Permission denied or not found:"));
        assertFalse(refused.getMessage().contains(REPOSITORY));
        assertEquals(Outcome.DENIED, refused.outcome());
    }

    @Test
    void forbidden() {
        on(MERGE, 403, "{\"message\":\"Resource not accessible\"}", "x-ratelimit-remaining", "4999");

        GithubFailureException refused = failure(() -> service().merge(CALLER, REPOSITORY, 12, "merge", SHA));

        assertTrue(refused.getMessage().startsWith("GitHub refused this for your account. Nothing was changed."));
        assertEquals(Outcome.DENIED, refused.outcome());
    }

    @ParameterizedTest
    @CsvSource({"403,x-ratelimit-remaining,0", "403,Retry-After,60", "429,x-ratelimit-remaining,0", "429,Retry-After,60"})
    void rateLimited(int status, String header, String value) {
        on(MERGE, status, "{\"message\":\"API rate limit exceeded\"}", header, value);

        GithubFailureException limited = failure(() -> service().merge(CALLER, REPOSITORY, 12, "merge", SHA));

        assertEquals("GitHub is limiting requests. Try again later.", limited.getMessage());
        assertEquals(Outcome.FAILED, limited.outcome());
    }

    @ParameterizedTest
    @CsvSource({"405,Pull Request is not mergeable", "409,Head branch was modified", "422,Reference cannot be deleted"})
    void githubsOwnRefusal_isShown(int status, String message) {
        on(MERGE, status, "{\"message\":\"" + message + "\"}");

        GithubFailureException refused = failure(() -> service().merge(CALLER, REPOSITORY, 12, "merge", SHA));

        assertEquals("GitHub said: " + message + ". Nothing was changed.", refused.getMessage());
        assertEquals(Outcome.FAILED, refused.outcome());
    }

    @Test
    void githubsErrorDetails_canBeTextOrObjects() {
        on(MERGE, 422, """
                {"message":"Unprocessable Entity","errors":["Can not approve your own pull request",
                 {"resource":"Release","field":"tag_name","code":"already_exists"},{"message":"Protected\\nbranch"}]}""");

        assertEquals("GitHub said: Unprocessable Entity; Can not approve your own pull request; tag_name already_exists; "
                        + "Protected branch. Nothing was changed.",
                failure(() -> service().merge(CALLER, REPOSITORY, 12, "merge", SHA)).getMessage());
    }

    @Test
    void aLongOrUnreadableRefusal_isShortened() {
        on(MERGE, 422, "{\"message\":\"" + "x".repeat(5000) + "\"}");
        assertTrue(failure(() -> service().merge(CALLER, REPOSITORY, 12, "merge", SHA)).getMessage().length() < 400);

        on(MERGE, 422, "<html>no</html>");
        assertEquals("GitHub refused the request. Nothing was changed.",
                failure(() -> service().merge(CALLER, REPOSITORY, 12, "merge", SHA)).getMessage());
    }

    @Test
    void aRenamedRepository_isNotFollowed() {
        on(MERGE, 307, "{\"message\":\"Moved\"}", "Location", "https://api.github.test/elsewhere");

        assertTrue(failure(() -> service().merge(CALLER, REPOSITORY, 12, "merge", SHA)).getMessage().contains("has moved"));
        assertEquals(1, requests.size());
    }

    @Test
    void aServerError_isUnavailableForARead_andUnknownForAWrite() {
        on("GET " + REPO + "/branches?per_page=100&page=1", 502, "");
        on(MERGE, 502, "");

        assertEquals(Outcome.FAILED, failure(() -> service().branches(CALLER, REPOSITORY)).outcome());
        assertEquals(Outcome.UNKNOWN, failure(() -> service().merge(CALLER, REPOSITORY, 12, "merge", SHA)).outcome());
    }

    // --- time limits and lost connections ------------------------------------------------------------------

    @Test
    void aSlowRead_timesOut() {
        on("GET " + REPO + "/branches?per_page=100&page=1", 200, "[]");
        Supplier<Mono<ClientResponse>> answer = routes.get("GET " + REPO + "/branches?per_page=100&page=1");
        routes.put("GET " + REPO + "/branches?per_page=100&page=1", () -> Mono.delay(SHORT.multipliedBy(10)).then(answer.get()));

        assertEquals("The request to GitHub timed out. Try again.",
                failure(() -> service(SHORT).branches(CALLER, REPOSITORY)).getMessage());
    }

    @Test
    void theLimitCoversTheBroker_andAWriteThatNeverLeftChangedNothing() {
        when(broker.accessToken(any())).thenReturn(Mono.never());

        assertEquals("The request to GitHub timed out. Try again.",
                failure(() -> service(SHORT).branches(CALLER, REPOSITORY)).getMessage());

        GithubFailureException write = failure(() -> service(SHORT).merge(CALLER, REPOSITORY, 12, "merge", SHA));
        assertEquals(Outcome.FAILED, write.outcome());
        assertTrue(write.getMessage().contains("Nothing was changed"));
        assertTrue(requests.isEmpty());
    }

    @Test
    void aWriteThatWasSentAndTimedOut_isUnknown() {
        routes.put(MERGE, Mono::never);

        GithubFailureException unknown = failure(() -> service(SHORT).merge(CALLER, REPOSITORY, 12, "merge", SHA));

        assertEquals(Outcome.UNKNOWN, unknown.outcome());
        assertTrue(unknown.getMessage().contains("It may have gone through, so check GitHub before retrying."));
    }

    @Test
    void aWriteWhoseLookupTimedOut_changedNothing() {
        routes.put("GET " + REPO + "/git/ref/heads/main", Mono::never);

        assertEquals(Outcome.FAILED,
                failure(() -> service(SHORT).createBranch(CALLER, REPOSITORY, "x", "main")).outcome());
    }

    @Test
    void aLostConnection_retriesAReadOnce_andNeverAWrite() {
        failOn("GET " + REPO + "/branches?per_page=100&page=1", new IOException("Connection reset by peer"));
        failOn(MERGE, new IOException("Connection reset by peer"));

        assertEquals(Outcome.FAILED, failure(() -> service().branches(CALLER, REPOSITORY)).outcome());
        assertEquals(2, requests.size());

        requests.clear();
        assertEquals(Outcome.UNKNOWN, failure(() -> service().merge(CALLER, REPOSITORY, 12, "merge", SHA)).outcome());
        assertEquals(1, requests.size());
    }

    @Test
    void aWriteThatCouldNotConnect_changedNothing() {
        failOn(MERGE, new ConnectException("Connection refused"));

        assertEquals(Outcome.FAILED, failure(() -> service().merge(CALLER, REPOSITORY, 12, "merge", SHA)).outcome());
    }

    @Test
    void aWriteWithAnUnreadableAnswer_isUnknown() {
        on(MERGE, 200, "not json");

        assertEquals(Outcome.UNKNOWN, failure(() -> service().merge(CALLER, REPOSITORY, 12, "merge", SHA)).outcome());
    }
}
