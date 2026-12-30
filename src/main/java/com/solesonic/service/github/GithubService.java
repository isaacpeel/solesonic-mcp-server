package com.solesonic.service.github;

import com.solesonic.mcp.exception.McpToolFailureException;
import com.solesonic.mcp.exception.github.GithubFailureException;
import com.solesonic.mcp.security.github.GithubWriteAttempt;
import com.solesonic.mcp.security.identity.CallerIdentity;
import com.solesonic.model.github.GithubApi.ChangedFile;
import com.solesonic.model.github.GithubApi.Commit;
import com.solesonic.model.github.GithubApi.Compared;
import com.solesonic.model.github.GithubApi.Contents;
import com.solesonic.model.github.GithubApi.CreatedPullRequest;
import com.solesonic.model.github.GithubApi.CreatedReview;
import com.solesonic.model.github.GithubApi.GitRef;
import com.solesonic.model.github.GithubApi.Merge;
import com.solesonic.model.github.GithubApi.NamedRef;
import com.solesonic.model.github.GithubApi.NewPullRequest;
import com.solesonic.model.github.GithubApi.NewRef;
import com.solesonic.model.github.GithubApi.NewRelease;
import com.solesonic.model.github.GithubApi.NewReview;
import com.solesonic.model.github.GithubApi.PullRequest;
import com.solesonic.model.github.GithubApi.Release;
import com.solesonic.model.github.GithubApi.Repository;
import com.solesonic.model.github.GithubApi.Review;
import com.solesonic.model.github.GithubApi.SearchCount;
import com.solesonic.model.github.GithubApi.Sha;
import com.solesonic.model.github.GithubApi.Tree;
import com.solesonic.model.github.GithubApi.TreeEntry;
import com.solesonic.model.github.GithubApi.User;
import com.solesonic.model.github.GithubToolResults.CommitSummary;
import com.solesonic.model.github.GithubToolResults.Comparison;
import com.solesonic.model.github.GithubToolResults.FileList;
import com.solesonic.model.github.GithubToolResults.FileText;
import com.solesonic.model.github.GithubToolResults.GithubWriteResult;
import com.solesonic.model.github.GithubToolResults.PullRequestDetails;
import com.solesonic.model.github.GithubToolResults.PullRequestFile;
import com.solesonic.model.github.GithubToolResults.PullRequestFiles;
import com.solesonic.model.github.GithubToolResults.PullRequestList;
import com.solesonic.model.github.GithubToolResults.PullRequestSummary;
import com.solesonic.model.github.GithubToolResults.RefList;
import com.solesonic.model.github.GithubToolResults.RefSummary;
import com.solesonic.model.github.GithubToolResults.ReleaseList;
import com.solesonic.model.github.GithubToolResults.ReleaseSummary;
import com.solesonic.model.github.GithubToolResults.RepositoryList;
import com.solesonic.model.github.GithubToolResults.RepositoryState;
import com.solesonic.model.github.GithubToolResults.RepositorySummary;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.codec.DecodingException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.net.ConnectException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.solesonic.mcp.config.github.GithubConstants.GITHUB_API_WEB_CLIENT;

/**
 * GitHub's REST API as the calling user. A read answers or fails within 5 seconds and a write within 10, token broker
 * included. Every failure is an {@link McpToolFailureException} with a message for the user.
 */
@Service
public class GithubService {
    private static final Logger log = LoggerFactory.getLogger(GithubService.class);

    static final Duration READ_LIMIT = Duration.ofSeconds(5);
    static final Duration WRITE_LIMIT = Duration.ofSeconds(10);

    private static final int PAGE_SIZE = 100;
    private static final int MAX_PAGES = 10;
    /** GitHub's limit for a comparison. */
    private static final int MAX_COMPARED_FILES = 300;
    /** Of all diffs in one answer, so that a language model can read them together. */
    private static final int MAX_PATCH_CHARACTERS = 200_000;
    private static final int MAX_LISTED_FILES = 5_000;
    private static final int MAX_FILE_CHARACTERS = 100_000;

    private static final String OWNER = "[A-Za-z0-9][A-Za-z0-9_-]{0,99}";
    private static final String NAME = "(?!\\.{1,2}(?:/|$))[A-Za-z0-9._-]{1,100}";
    private static final Pattern REPOSITORY = Pattern.compile("(" + OWNER + ")/(" + NAME + ")");
    private static final Pattern PULL_REQUEST_URL =
            Pattern.compile("https://github\\.com/(" + OWNER + "/" + NAME + ")/pull/([0-9]{1,9})(?:[/?#].*)?");
    private static final Pattern FULL_SHA = Pattern.compile("[0-9a-fA-F]{40}");
    /** Git's rules for a ref name that matter here. No part may be "." or "..", which would change the URL's path. */
    private static final Pattern REF = Pattern.compile(
            "(?!.*(?:\\.\\.|@\\{|//|/\\.))(?![./-])[^\\s\\p{Cntrl}~^:?*\\[\\\\]{1,250}(?<![./])",
            //Without DOTALL a line separator would hide what follows it from the first check.
            Pattern.DOTALL);
    /** No part may be empty, "." or "..", which would change the URL's path. */
    private static final Pattern PATH = Pattern.compile(
            "(?!.{1001})(?!\\.{1,2}(?:/|$))[^/\\p{Cntrl}]+(?:/(?!\\.{1,2}(?:/|$))[^/\\p{Cntrl}]+)*");
    private static final Set<String> MERGE_METHODS = Set.of("merge", "squash", "rebase");

    private static final String REPO = "/repos/{owner}/{name}";
    private static final String BRANCHES = "heads";
    private static final String TAGS = "tags";

    private record RepositoryName(String owner, String name) {
        @Override
        public String toString() {
            return owner + "/" + name;
        }
    }

    private record Page<T>(int number, List<T> items, boolean hasNext) {
    }

    private record Listed<T>(List<T> items, boolean truncated) {
    }

    private final WebClient webClient;
    private final Duration readLimit;
    private final Duration writeLimit;

    @Autowired
    public GithubService(@Qualifier(GITHUB_API_WEB_CLIENT) WebClient webClient) {
        this(webClient, READ_LIMIT, WRITE_LIMIT);
    }

    public GithubService(WebClient webClient, Duration readLimit, Duration writeLimit) {
        this.webClient = webClient;
        this.readLimit = readLimit;
        this.writeLimit = writeLimit;
    }

    // --- reads ---------------------------------------------------------------------------------------------

    public PullRequestDetails pullRequest(CallerIdentity caller, String repository, Integer number, String url) {
        if (StringUtils.isNotBlank(url)) {
            Matcher matcher = PULL_REQUEST_URL.matcher(url.strip());

            if (repository != null || number != null || !matcher.matches()) {
                throw new McpToolFailureException("Give either a repository and a number, or only a url like "
                        + "https://github.com/owner/name/pull/12");
            }

            return pullRequest(caller, matcher.group(1), Integer.valueOf(matcher.group(2)), null);
        }

        RepositoryName name = repositoryName(repository);
        requirePositive(number, "number");

        Mono<PullRequest> pullRequest = get(caller, PullRequest.class, REPO + "/pulls/{number}",
                name.owner(), name.name(), number);
        Mono<Listed<Review>> reviews = list(caller, Review.class, REPO + "/pulls/{number}/reviews?",
                name.owner(), name.name(), number);

        return read(Mono.zip(pullRequest, reviews, (found, reviewed) -> new PullRequestDetails(
                name.toString(),
                found.number(),
                found.title(),
                login(found.user()),
                Boolean.TRUE.equals(found.merged()) ? "merged" : found.state(),
                Boolean.TRUE.equals(found.draft()),
                found.head().sha(),
                reviewStatus(reviewed.items()))));
    }

    public PullRequestList openPullRequests(CallerIdentity caller, String repository) {
        RepositoryName name = repositoryName(repository);

        return read(list(caller, PullRequest.class, REPO + "/pulls?state=open&", name.owner(), name.name())
                .map(listed -> new PullRequestList(name.toString(),
                        listed.items().stream()
                                .map(found -> new PullRequestSummary(found.number(), found.title(),
                                        login(found.user()), found.createdAt()))
                                .toList(),
                        listed.truncated())));
    }

    public PullRequestFiles pullRequestFiles(CallerIdentity caller, String repository, Integer number) {
        RepositoryName name = repositoryName(repository);
        requirePositive(number, "number");

        return read(list(caller, ChangedFile.class, REPO + "/pulls/{number}/files?", name.owner(), name.name(), number)
                .map(listed -> new PullRequestFiles(name.toString(), number, withinTheSizeLimit(listed.items()),
                        listed.truncated())));
    }

    /** Without a base, compares with the repository's default branch. */
    public Comparison compare(CallerIdentity caller, String repository, String base, String head) {
        RepositoryName name = repositoryName(repository);
        requireRef(head, "head");
        boolean named = StringUtils.isNotBlank(base);
        if (named) {
            requireRef(base, "base");
        }

        Mono<String> from = named
                ? Mono.just(base)
                : get(caller, Repository.class, REPO, name.owner(), name.name()).map(Repository::defaultBranch);

        return read(from.flatMap(found -> get(caller, Compared.class, REPO + "/compare/{base}...{head}",
                name.owner(), name.name(), found, head)
                .map(compared -> new Comparison(name.toString(), found, head, compared.totalCommits(),
                        compared.commits().stream()
                                .map(commit -> commitSummary(commit, commit.commit().message()))
                                .toList(),
                        withinTheSizeLimit(compared.files()),
                        compared.files().size() >= MAX_COMPARED_FILES))));
    }

    /** Whole diffs in GitHub's order, up to the first that would pass the limit. */
    private static List<PullRequestFile> withinTheSizeLimit(List<ChangedFile> changed) {
        List<PullRequestFile> files = new ArrayList<>();
        int characters = 0;
        boolean full = false;

        for (ChangedFile file : changed) {
            int length = StringUtils.length(file.patch());
            full = full || characters + length > MAX_PATCH_CHARACTERS;
            boolean omitted = full || file.patch() == null;
            characters += omitted ? 0 : length;

            files.add(new PullRequestFile(file.filename(), file.previousFilename(), file.status(), file.additions(),
                    file.deletions(), omitted ? null : file.patch(), omitted));
        }

        return files;
    }

    /** The repositories the user can reach, their own and others', last pushed first. */
    public RepositoryList repositories(CallerIdentity caller) {
        return read(list(caller, Repository.class, "/user/repos?sort=pushed&")
                .map(listed -> new RepositoryList(
                        listed.items().stream()
                                .map(found -> new RepositorySummary(found.fullName(), found.visibility(),
                                        Boolean.TRUE.equals(found.archived())))
                                .toList(),
                        listed.truncated())));
    }

    public RepositoryState repository(CallerIdentity caller, String repository) {
        RepositoryName name = repositoryName(repository);

        return read(get(caller, Repository.class, REPO, name.owner(), name.name()).flatMap(found -> {
            Mono<Optional<CommitSummary>> latestCommit = getAll(caller, Commit.class,
                    REPO + "/commits?sha={branch}&per_page=1", name.owner(), name.name(), found.defaultBranch())
                    .map(commits -> commits.stream().findFirst().map(GithubService::commitSummary))
                    //An empty repository has a default branch but no commit, which GitHub answers with 409.
                    .onErrorResume(GithubService::isConflict, _ -> Mono.just(Optional.empty()));

            Mono<SearchCount> openIssues = get(caller, SearchCount.class, "/search/issues?q={query}&per_page=1",
                    "repo:" + name + " is:issue is:open");

            return Mono.zip(latestCommit, openIssues, (commit, issues) -> new RepositoryState(
                    name.toString(), found.defaultBranch(), commit.orElse(null), issues.totalCount()));
        }));
    }

    public RefList branches(CallerIdentity caller, String repository) {
        return refs(caller, repository, "/branches?");
    }

    public RefList tags(CallerIdentity caller, String repository) {
        return refs(caller, repository, "/tags?");
    }

    private RefList refs(CallerIdentity caller, String repository, String path) {
        RepositoryName name = repositoryName(repository);

        return read(list(caller, NamedRef.class, REPO + path, name.owner(), name.name())
                .map(listed -> new RefList(name.toString(),
                        listed.items().stream().map(ref -> new RefSummary(ref.name(), ref.commit().sha())).toList(),
                        listed.truncated())));
    }

    public ReleaseList releases(CallerIdentity caller, String repository) {
        RepositoryName name = repositoryName(repository);

        return read(list(caller, Release.class, REPO + "/releases?", name.owner(), name.name())
                .map(listed -> new ReleaseList(name.toString(),
                        listed.items().stream()
                                .map(release -> new ReleaseSummary(release.id(), release.tagName(), release.name(),
                                        release.htmlUrl(), Boolean.TRUE.equals(release.draft())))
                                .toList(),
                        listed.truncated())));
    }

    /** The paths of a repository's files. Without a ref, those of its default branch. */
    public FileList files(CallerIdentity caller, String repository, String ref) {
        RepositoryName name = repositoryName(repository);
        String named = StringUtils.trimToNull(ref);
        if (named != null) {
            requireRef(named, "ref");
        }

        String from = StringUtils.defaultString(named, "HEAD");

        return read(get(caller, Tree.class, REPO + "/git/trees" + pathTemplate(from) + "?recursive=1",
                pathVariables(name, from))
                .map(tree -> {
                    List<String> paths = tree.tree().stream()
                            .filter(entry -> "blob".equals(entry.type()))
                            .map(TreeEntry::path)
                            .toList();

                    return new FileList(name.toString(), named, paths.stream().limit(MAX_LISTED_FILES).toList(),
                            Boolean.TRUE.equals(tree.truncated()) || paths.size() > MAX_LISTED_FILES);
                }));
    }

    /** One text file. Without a ref, as it is on the default branch. */
    public FileText file(CallerIdentity caller, String repository, String path, String ref) {
        RepositoryName name = repositoryName(repository);
        if (path == null || !PATH.matcher(path).matches()) {
            throw new McpToolFailureException("path must be a file's path in the repository, like docs/setup.md");
        }

        String named = StringUtils.trimToNull(ref);
        if (named != null) {
            requireRef(named, "ref");
        }

        List<Object> variables = new ArrayList<>(Arrays.asList(pathVariables(name, path)));
        if (named != null) {
            variables.add(named);
        }

        return read(get(caller, Contents.class,
                REPO + "/contents" + pathTemplate(path) + (named == null ? "" : "?ref={ref}"), variables.toArray())
                //A directory is answered with a list.
                .onErrorMap(DecodingException.class, _ -> notAFile())
                .map(contents -> {
                    String text = text(contents);

                    return new FileText(name.toString(), named, path, StringUtils.left(text, MAX_FILE_CHARACTERS),
                            text.length() > MAX_FILE_CHARACTERS);
                }));
    }

    private static String text(Contents contents) {
        if (!"file".equals(contents.type())) {
            throw notAFile();
        }

        if (!"base64".equals(contents.encoding())) {
            throw GithubFailureException.rejected(422, "This file is too large to read.");
        }

        String text = new String(Base64.getMimeDecoder().decode(contents.content()), StandardCharsets.UTF_8);
        if (text.indexOf('\0') >= 0) {
            throw GithubFailureException.rejected(422, "This file isn't text.");
        }

        return text;
    }

    private static GithubFailureException notAFile() {
        return GithubFailureException.rejected(422, "This path isn't a file.");
    }

    // --- writes --------------------------------------------------------------------------------------------

    public GithubWriteResult createPullRequest(CallerIdentity caller, String repository, String head, String base,
                                               String title, String description) {
        RepositoryName name = repositoryName(repository);
        requireRef(head, "head");
        requireRef(base, "base");
        requireText(title, "title");
        requireText(description, "description");

        return write(attempt -> send(caller, attempt, HttpMethod.POST, new NewPullRequest(title, head, base, description),
                CreatedPullRequest.class, REPO + "/pulls", name.owner(), name.name())
                .map(created -> new GithubWriteResult("github_create_pull_request", name.toString(),
                        "Created pull request #" + created.number() + " from " + head + " into " + base,
                        null, created.htmlUrl(), null, false)));
    }

    public GithubWriteResult approve(CallerIdentity caller, String repository, Integer number, String expectedHeadSha,
                                     String body) {
        requireFullSha(expectedHeadSha);

        return review(caller, "github_approve_pull_request", repository, number,
                new NewReview(expectedHeadSha, "APPROVE", StringUtils.trimToNull(body)), "Approved pull request #");
    }

    public GithubWriteResult comment(CallerIdentity caller, String repository, Integer number, String body) {
        requireText(body, "body");

        return review(caller, "github_comment_pull_request", repository, number,
                new NewReview(null, "COMMENT", body), "Commented on pull request #");
    }

    private GithubWriteResult review(CallerIdentity caller, String action, String repository, Integer number,
                                     NewReview review, String done) {
        RepositoryName name = repositoryName(repository);
        requirePositive(number, "number");

        return write(attempt -> send(caller, attempt, HttpMethod.POST, review, CreatedReview.class,
                REPO + "/pulls/{number}/reviews", name.owner(), name.name(), number)
                .map(created -> new GithubWriteResult(action, name.toString(), done + number,
                        review.commitId(), created.htmlUrl(), null, false)));
    }

    public GithubWriteResult merge(CallerIdentity caller, String repository, Integer number, String method,
                                   String expectedHeadSha) {
        RepositoryName name = repositoryName(repository);
        requirePositive(number, "number");
        requireFullSha(expectedHeadSha);

        if (method == null || !MERGE_METHODS.contains(method)) {
            throw new McpToolFailureException("method must be merge, squash or rebase");
        }

        return write(attempt -> send(caller, attempt, HttpMethod.PUT, new Merge(method, expectedHeadSha), Sha.class,
                REPO + "/pulls/{number}/merge", name.owner(), name.name(), number)
                .map(merged -> new GithubWriteResult("github_merge_pull_request", name.toString(),
                        "Merged pull request #" + number + " (" + method + ")", merged.sha(), null, null, false)));
    }

    public GithubWriteResult createBranch(CallerIdentity caller, String repository, String branch, String from) {
        return createRef(caller, "github_create_branch", repository, BRANCHES, "branch", branch, "from", from);
    }

    public GithubWriteResult createTag(CallerIdentity caller, String repository, String tag, String target) {
        return createRef(caller, "github_create_tag", repository, TAGS, "tag", tag, "target", target);
    }

    private GithubWriteResult createRef(CallerIdentity caller, String action, String repository, String kind,
                                        String label, String ref, String baseLabel, String base) {
        RepositoryName name = repositoryName(repository);
        requireRef(ref, label);
        requireRef(base, baseLabel);

        return write(attempt -> {
            Mono<String> sha = FULL_SHA.matcher(base).matches()
                    ? Mono.just(base)
                    : ref(caller, name, BRANCHES, base);

            return sha.flatMap(found -> send(caller, attempt, HttpMethod.POST,
                    new NewRef("refs/" + kind + "/" + ref, found), GitRef.class,
                    REPO + "/git/refs", name.owner(), name.name())
                    .map(_ -> new GithubWriteResult(action, name.toString(),
                            "Created " + label + " " + ref + " at " + found, found, null, null, false)));
        });
    }

    public GithubWriteResult createRelease(CallerIdentity caller, String repository, String tag, String title,
                                           String description) {
        RepositoryName name = repositoryName(repository);
        requireRef(tag, "tag");
        requireText(title, "title");
        requireText(description, "description");

        //GitHub would create a missing tag by itself, so the tag is looked up first.
        return write(attempt -> ref(caller, name, TAGS, tag)
                .onErrorMap(GithubService::isNotFound, _ -> GithubFailureException.rejected(404,
                        "Your GitHub account can't see a tag with this name in this repository. Create the tag first."))
                .flatMap(_ -> send(caller, attempt, HttpMethod.POST, new NewRelease(tag, title, description),
                        Release.class, REPO + "/releases", name.owner(), name.name()))
                .map(release -> new GithubWriteResult("github_create_release", name.toString(),
                        "Published a release for tag " + tag, null, release.htmlUrl(), release.id(), false)));
    }

    // --- deletes -------------------------------------------------------------------------------------------

    public GithubWriteResult deleteBranch(CallerIdentity caller, String repository, String branch) {
        return deleteRef(caller, "github_delete_branch", repository, BRANCHES, "branch", branch);
    }

    public GithubWriteResult deleteTag(CallerIdentity caller, String repository, String tag) {
        return deleteRef(caller, "github_delete_tag", repository, TAGS, "tag", tag);
    }

    private GithubWriteResult deleteRef(CallerIdentity caller, String action, String repository, String kind,
                                        String label, String ref) {
        RepositoryName name = repositoryName(repository);
        requireRef(ref, label);

        return write(attempt -> delete(caller, attempt, REPO + "/git/refs/" + kind + pathTemplate(ref),
                pathVariables(name, ref))
                .thenReturn(new GithubWriteResult(action, name.toString(), "Deleted " + label + " " + ref,
                        null, null, null, false)));
    }

    public GithubWriteResult deleteRelease(CallerIdentity caller, String repository, Long releaseId) {
        RepositoryName name = repositoryName(repository);
        requirePositive(releaseId, "releaseId");

        return write(attempt -> delete(caller, attempt, REPO + "/releases/{id}", name.owner(), name.name(), releaseId)
                .thenReturn(new GithubWriteResult("github_delete_release", name.toString(),
                        "Deleted release " + releaseId + "; its tag is still there", null, null, releaseId, false)));
    }

    // --- time limits and failures --------------------------------------------------------------------------

    private <T> T read(Mono<T> work) {
        return work.switchIfEmpty(Mono.error(() -> new IllegalStateException("GitHub answered without a body")))
                .timeout(readLimit)
                .onErrorMap(GithubService::readFailure)
                .block();
    }

    private GithubWriteResult write(Function<GithubWriteAttempt, Mono<GithubWriteResult>> work) {
        GithubWriteAttempt attempt = new GithubWriteAttempt();

        return work.apply(attempt)
                .switchIfEmpty(Mono.error(() -> new IllegalStateException("GitHub answered without a body")))
                .timeout(writeLimit)
                .onErrorMap(failure -> writeFailure(failure, attempt))
                .block();
    }

    private static Throwable readFailure(Throwable failure) {
        if (failure instanceof GithubFailureException) {
            return failure;
        }

        log.warn("A GitHub read failed", failure);

        return failure instanceof TimeoutException
                ? GithubFailureException.readTimedOut()
                : GithubFailureException.unavailable();
    }

    private static Throwable writeFailure(Throwable failure, GithubWriteAttempt attempt) {
        if (failure instanceof GithubFailureException) {
            return failure;
        }

        boolean unsent = attempt.abandon() || neverConnected(failure);
        log.warn("A GitHub write failed, sent={}", !unsent, failure);

        return unsent ? GithubFailureException.notSent() : GithubFailureException.outcomeUnknown();
    }

    private static boolean neverConnected(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConnectException || cause instanceof UnknownHostException) {
                return true;
            }
        }

        return false;
    }

    private static boolean isNotFound(Throwable failure) {
        return failure instanceof GithubFailureException github && github.isNotFound();
    }

    private static boolean isConflict(Throwable failure) {
        return failure instanceof GithubFailureException github && github.isConflict();
    }

    // --- requests ------------------------------------------------------------------------------------------

    private <T> Mono<T> get(CallerIdentity caller, Class<T> type, String uri, Object... variables) {
        return webClient.get().uri(uri, variables).attributes(caller.requestAttributes()).retrieve().bodyToMono(type);
    }

    private <T> Mono<List<T>> getAll(CallerIdentity caller, Class<T> type, String uri, Object... variables) {
        return webClient.get().uri(uri, variables).attributes(caller.requestAttributes()).retrieve()
                .bodyToFlux(type).collectList();
    }

    /** Reads pages of 100, up to 1,000 items. {@code uri} ends where the paging parameters go. */
    private <T> Mono<Listed<T>> list(CallerIdentity caller, Class<T> type, String uri, Object... variables) {
        return page(caller, type, uri, variables, 1)
                .expand(page -> page.hasNext() && page.number() < MAX_PAGES
                        ? page(caller, type, uri, variables, page.number() + 1)
                        : Mono.empty())
                .collectList()
                .map(pages -> new Listed<>(pages.stream().flatMap(page -> page.items().stream()).toList(),
                        pages.getLast().hasNext()));
    }

    private <T> Mono<Page<T>> page(CallerIdentity caller, Class<T> type, String uri, Object[] variables, int number) {
        return webClient.get()
                .uri(uri + "per_page=" + PAGE_SIZE + "&page=" + number, variables)
                .attributes(caller.requestAttributes())
                .retrieve()
                .toEntityList(type)
                .map(entity -> new Page<>(number,
                        entity.getBody() == null ? List.of() : entity.getBody(),
                        StringUtils.contains(entity.getHeaders().getFirst(HttpHeaders.LINK), "rel=\"next\"")));
    }

    private <T> Mono<T> send(CallerIdentity caller, GithubWriteAttempt attempt, HttpMethod method, Object body,
                             Class<T> type, String uri, Object... variables) {
        return webClient.method(method)
                .uri(uri, variables)
                .attributes(caller.requestAttributes())
                .attribute(GithubWriteAttempt.REQUEST_ATTRIBUTE, attempt)
                .bodyValue(body)
                .retrieve()
                .bodyToMono(type);
    }

    private Mono<Void> delete(CallerIdentity caller, GithubWriteAttempt attempt, String uri, Object... variables) {
        return webClient.delete()
                .uri(uri, variables)
                .attributes(caller.requestAttributes())
                .attribute(GithubWriteAttempt.REQUEST_ATTRIBUTE, attempt)
                .retrieve()
                .toBodilessEntity()
                .then();
    }

    private Mono<String> ref(CallerIdentity caller, RepositoryName name, String kind, String ref) {
        return get(caller, GitRef.class, REPO + "/git/ref/" + kind + pathTemplate(ref), pathVariables(name, ref))
                .map(found -> found.object().sha());
    }

    /** One path segment per part of the name, so that {@code feature/x} keeps its slash. */
    private static String pathTemplate(String ref) {
        return IntStream.range(0, ref.split("/").length)
                .mapToObj(part -> "/{part" + part + "}")
                .collect(Collectors.joining());
    }

    private static Object[] pathVariables(RepositoryName name, String ref) {
        List<Object> variables = new ArrayList<>(List.of(name.owner(), name.name()));
        variables.addAll(Arrays.asList(ref.split("/")));
        return variables.toArray();
    }

    // --- input ---------------------------------------------------------------------------------------------

    private static RepositoryName repositoryName(String repository) {
        Matcher matcher = REPOSITORY.matcher(StringUtils.defaultString(repository));

        if (!matcher.matches()) {
            throw new McpToolFailureException("repository must be owner/name");
        }

        return new RepositoryName(matcher.group(1), matcher.group(2));
    }

    private static void requirePositive(Number value, String label) {
        if (value == null || value.longValue() < 1) {
            throw new McpToolFailureException(label + " must be a positive number");
        }
    }

    private static void requireFullSha(String expectedHeadSha) {
        if (expectedHeadSha == null || !FULL_SHA.matcher(expectedHeadSha).matches()) {
            throw new McpToolFailureException("expectedHeadSha must be the pull request's full head commit SHA");
        }
    }

    private static void requireRef(String ref, String label) {
        if (ref == null || !REF.matcher(ref).matches()) {
            throw new McpToolFailureException(label + " isn't a valid Git name");
        }
    }

    private static void requireText(String text, String label) {
        if (StringUtils.isBlank(text)) {
            throw new McpToolFailureException(label + " is required");
        }
    }

    // --- results -------------------------------------------------------------------------------------------

    /** GitHub sends no user for a deleted account, and shows it as "ghost". */
    private static String login(User user) {
        return user == null ? "ghost" : user.login();
    }

    /** Reviews come oldest first. A comment doesn't change a reviewer's verdict; a dismissal removes it. */
    private static String reviewStatus(List<Review> reviews) {
        Map<String, String> verdicts = new TreeMap<>();

        for (Review review : reviews) {
            switch (review.state()) {
                case "APPROVED", "CHANGES_REQUESTED" -> verdicts.put(login(review.user()), review.state());
                case "DISMISSED" -> verdicts.remove(login(review.user()));
                default -> { }
            }
        }

        if (verdicts.containsValue("CHANGES_REQUESTED")) {
            return "changes_requested";
        }

        return verdicts.isEmpty() ? "none" : "approved";
    }

    private static CommitSummary commitSummary(Commit commit) {
        return commitSummary(commit, commit.commit().message().lines().findFirst().orElse(""));
    }

    private static CommitSummary commitSummary(Commit commit, String message) {
        return new CommitSummary(commit.sha(), message,
                commit.commit().author() == null ? null : commit.commit().author().name(),
                commit.commit().author() == null ? null : commit.commit().author().date());
    }
}
