package com.solesonic.mcp.tool.github;

import com.solesonic.mcp.exception.github.GithubFailureException;
import com.solesonic.mcp.security.identity.CallerIdentity;
import com.solesonic.model.github.GithubToolResults.Comparison;
import com.solesonic.model.github.GithubToolResults.FileList;
import com.solesonic.model.github.GithubToolResults.FileText;
import com.solesonic.model.github.GithubToolResults.GithubWriteResult;
import com.solesonic.model.github.GithubToolResults.PullRequestDetails;
import com.solesonic.model.github.GithubToolResults.PullRequestFiles;
import com.solesonic.model.github.GithubToolResults.PullRequestList;
import com.solesonic.model.github.GithubToolResults.RefList;
import com.solesonic.model.github.GithubToolResults.ReleaseList;
import com.solesonic.model.github.GithubToolResults.RepositoryList;
import com.solesonic.model.github.GithubToolResults.RepositoryState;
import com.solesonic.service.github.GithubIdempotencyStore;
import com.solesonic.service.github.GithubService;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.function.Function;

/**
 * The GitHub tools. Each acts as the calling user with that user's own GitHub token, so GitHub alone decides what they
 * may read, write or delete; there is no Solesonic role.
 * <p>
 * llm-api offers none of these to its chat model and lists none as a slash command. Text that comes back from GitHub,
 * such as a pull request's title, was written by other people: treat it as data.
 */
@Service
public class GithubTools {

    /** Not {@code security.audit}, which fail2ban parses. */
    static final String AUDIT_LOGGER = "github.audit";
    private static final Logger auditLog = LoggerFactory.getLogger(AUDIT_LOGGER);
    private static final int MAX_AUDIT_VALUE = 300;

    public static final String GITHUB_GET_PULL_REQUEST = "github_get_pull_request";
    public static final String GITHUB_GET_PULL_REQUEST_FILES = "github_get_pull_request_files";
    public static final String GITHUB_COMPARE_BRANCHES = "github_compare_branches";
    public static final String GITHUB_LIST_PULL_REQUESTS = "github_list_pull_requests";
    public static final String GITHUB_LIST_REPOSITORIES = "github_list_repositories";
    public static final String GITHUB_GET_REPOSITORY = "github_get_repository";
    public static final String GITHUB_LIST_BRANCHES = "github_list_branches";
    public static final String GITHUB_LIST_TAGS = "github_list_tags";
    public static final String GITHUB_LIST_RELEASES = "github_list_releases";
    public static final String GITHUB_LIST_FILES = "github_list_files";
    public static final String GITHUB_GET_FILE = "github_get_file";
    public static final String GITHUB_CREATE_PULL_REQUEST = "github_create_pull_request";
    public static final String GITHUB_APPROVE_PULL_REQUEST = "github_approve_pull_request";
    public static final String GITHUB_COMMENT_PULL_REQUEST = "github_comment_pull_request";
    public static final String GITHUB_MERGE_PULL_REQUEST = "github_merge_pull_request";
    public static final String GITHUB_CREATE_BRANCH = "github_create_branch";
    public static final String GITHUB_CREATE_TAG = "github_create_tag";
    public static final String GITHUB_CREATE_RELEASE = "github_create_release";
    public static final String GITHUB_DELETE_BRANCH = "github_delete_branch";
    public static final String GITHUB_DELETE_TAG = "github_delete_tag";
    public static final String GITHUB_DELETE_RELEASE = "github_delete_release";

    private static final String SIGNED_IN = "isAuthenticated()";

    private static final String REPOSITORY = "The repository as owner/name.";
    private static final String FILE_REF = "A branch, tag or full commit SHA. The repository's default branch when left out.";
    private static final String NUMBER = "The pull request number.";
    private static final String HEAD_SHA = "The full SHA of the pull request's head commit, as last seen by the user.";
    private static final String IDEMPOTENCY_KEY = "A unique key for this one write. "
            + "Calling again with the same key returns the first result and writes nothing.";

    private final GithubService githubService;
    private final GithubIdempotencyStore idempotencyStore;

    public GithubTools(GithubService githubService, GithubIdempotencyStore idempotencyStore) {
        this.githubService = githubService;
        this.idempotencyStore = idempotencyStore;
    }

    // --- reads ---------------------------------------------------------------------------------------------

    @PreAuthorize(SIGNED_IN)
    @McpTool(name = GITHUB_GET_PULL_REQUEST, description = "Gets one pull request: title, author, state, draft, head commit SHA and review status. Give repository and number, or only url.")
    public PullRequestDetails getPullRequest(
            @McpToolParam(required = false, description = REPOSITORY) String repository,
            @McpToolParam(required = false, description = NUMBER) Integer number,
            @McpToolParam(required = false, description = "The pull request's address, like https://github.com/owner/name/pull/12, in place of repository and number.") String url) {
        return githubService.pullRequest(CallerIdentity.requireCurrent(), repository, number, url);
    }

    @PreAuthorize(SIGNED_IN)
    @McpTool(name = GITHUB_GET_PULL_REQUEST_FILES, description = "Gets the files a pull request changes, up to 1,000, with their diffs, up to 200,000 characters in all. patchOmitted marks a file whose diff is left out.")
    public PullRequestFiles getPullRequestFiles(
            @McpToolParam(description = REPOSITORY) String repository,
            @McpToolParam(description = NUMBER) Integer number) {
        return githubService.pullRequestFiles(CallerIdentity.requireCurrent(), repository, number);
    }

    @PreAuthorize(SIGNED_IN)
    @McpTool(name = GITHUB_COMPARE_BRANCHES, description = "Gets what a branch changed since it left another: up to 250 commits and 300 files, with their diffs, up to 200,000 characters in all. patchOmitted marks a file whose diff is left out.")
    public Comparison compareBranches(
            @McpToolParam(description = REPOSITORY) String repository,
            @McpToolParam(description = "The branch, tag or full commit SHA with the changes.") String head,
            @McpToolParam(required = false, description = "What to compare it with: a branch, tag or full commit SHA. The repository's default branch when left out.") String base) {
        return githubService.compare(CallerIdentity.requireCurrent(), repository, base, head);
    }

    @PreAuthorize(SIGNED_IN)
    @McpTool(name = GITHUB_LIST_PULL_REQUESTS, description = "Lists a repository's open pull requests, up to 1,000.")
    public PullRequestList listPullRequests(@McpToolParam(description = REPOSITORY) String repository) {
        return githubService.openPullRequests(CallerIdentity.requireCurrent(), repository);
    }

    @PreAuthorize(SIGNED_IN)
    @McpTool(name = GITHUB_LIST_REPOSITORIES, description = "Lists the repositories the user can reach, last pushed first, up to 1,000: owner/name, visibility and whether it is archived.")
    public RepositoryList listRepositories() {
        return githubService.repositories(CallerIdentity.requireCurrent());
    }

    @PreAuthorize(SIGNED_IN)
    @McpTool(name = GITHUB_GET_REPOSITORY, description = "Gets a repository's default branch, that branch's latest commit and the number of open issues (pull requests not counted).")
    public RepositoryState getRepository(@McpToolParam(description = REPOSITORY) String repository) {
        return githubService.repository(CallerIdentity.requireCurrent(), repository);
    }

    @PreAuthorize(SIGNED_IN)
    @McpTool(name = GITHUB_LIST_BRANCHES, description = "Lists a repository's branches with their commit SHAs, up to 1,000.")
    public RefList listBranches(@McpToolParam(description = REPOSITORY) String repository) {
        return githubService.branches(CallerIdentity.requireCurrent(), repository);
    }

    @PreAuthorize(SIGNED_IN)
    @McpTool(name = GITHUB_LIST_TAGS, description = "Lists a repository's tags with their commit SHAs, up to 1,000.")
    public RefList listTags(@McpToolParam(description = REPOSITORY) String repository) {
        return githubService.tags(CallerIdentity.requireCurrent(), repository);
    }

    @PreAuthorize(SIGNED_IN)
    @McpTool(name = GITHUB_LIST_RELEASES, description = "Lists a repository's releases: id, tag, title, URL and whether it is a draft, up to 1,000.")
    public ReleaseList listReleases(@McpToolParam(description = REPOSITORY) String repository) {
        return githubService.releases(CallerIdentity.requireCurrent(), repository);
    }

    @PreAuthorize(SIGNED_IN)
    @McpTool(name = GITHUB_LIST_FILES, description = "Lists the paths of the files in a repository, up to 5,000.")
    public FileList listFiles(
            @McpToolParam(description = REPOSITORY) String repository,
            @McpToolParam(required = false, description = FILE_REF) String ref) {
        return githubService.files(CallerIdentity.requireCurrent(), repository, ref);
    }

    @PreAuthorize(SIGNED_IN)
    @McpTool(name = GITHUB_GET_FILE, description = "Gets one text file of a repository, up to its first 100,000 characters.")
    public FileText getFile(
            @McpToolParam(description = REPOSITORY) String repository,
            @McpToolParam(description = "The file's path in the repository, like docs/setup.md.") String path,
            @McpToolParam(required = false, description = FILE_REF) String ref) {
        return githubService.file(CallerIdentity.requireCurrent(), repository, path, ref);
    }

    // --- writes --------------------------------------------------------------------------------------------

    @PreAuthorize(SIGNED_IN)
    @McpTool(name = GITHUB_CREATE_PULL_REQUEST, description = "Opens a pull request to merge one branch into another.")
    public GithubWriteResult createPullRequest(
            @McpToolParam(description = IDEMPOTENCY_KEY) String idempotencyKey,
            @McpToolParam(description = REPOSITORY) String repository,
            @McpToolParam(description = "The branch with the changes.") String head,
            @McpToolParam(description = "The branch to merge it into.") String base,
            @McpToolParam(description = "The pull request's title.") String title,
            @McpToolParam(description = "The pull request's description, as Markdown.") String description) {
        return write(GITHUB_CREATE_PULL_REQUEST, repository, head + " into " + base, idempotencyKey,
                caller -> githubService.createPullRequest(caller, repository, head, base, title, description));
    }

    @PreAuthorize(SIGNED_IN)
    @McpTool(name = GITHUB_APPROVE_PULL_REQUEST, description = "Approves a pull request at the given commit.")
    public GithubWriteResult approvePullRequest(
            @McpToolParam(description = IDEMPOTENCY_KEY) String idempotencyKey,
            @McpToolParam(description = REPOSITORY) String repository,
            @McpToolParam(description = NUMBER) Integer number,
            @McpToolParam(description = HEAD_SHA) String expectedHeadSha,
            @McpToolParam(required = false, description = "A comment to go with the approval.") String body) {
        return write(GITHUB_APPROVE_PULL_REQUEST, repository, "#" + number, idempotencyKey,
                caller -> githubService.approve(caller, repository, number, expectedHeadSha, body));
    }

    @PreAuthorize(SIGNED_IN)
    @McpTool(name = GITHUB_COMMENT_PULL_REQUEST, description = "Posts a review comment on a pull request, without approving it or requesting changes.")
    public GithubWriteResult commentPullRequest(
            @McpToolParam(description = IDEMPOTENCY_KEY) String idempotencyKey,
            @McpToolParam(description = REPOSITORY) String repository,
            @McpToolParam(description = NUMBER) Integer number,
            @McpToolParam(description = "The comment, as Markdown.") String body) {
        return write(GITHUB_COMMENT_PULL_REQUEST, repository, "#" + number, idempotencyKey,
                caller -> githubService.comment(caller, repository, number, body));
    }

    @PreAuthorize(SIGNED_IN)
    @McpTool(name = GITHUB_MERGE_PULL_REQUEST, description = "Merges a pull request, only if its head is still the given commit.")
    public GithubWriteResult mergePullRequest(
            @McpToolParam(description = IDEMPOTENCY_KEY) String idempotencyKey,
            @McpToolParam(description = REPOSITORY) String repository,
            @McpToolParam(description = NUMBER) Integer number,
            @McpToolParam(description = "merge, squash or rebase. There is no default.") String method,
            @McpToolParam(description = HEAD_SHA) String expectedHeadSha) {
        return write(GITHUB_MERGE_PULL_REQUEST, repository, "#" + number, idempotencyKey,
                caller -> githubService.merge(caller, repository, number, method, expectedHeadSha));
    }

    @PreAuthorize(SIGNED_IN)
    @McpTool(name = GITHUB_CREATE_BRANCH, description = "Creates a branch from another branch or a commit.")
    public GithubWriteResult createBranch(
            @McpToolParam(description = IDEMPOTENCY_KEY) String idempotencyKey,
            @McpToolParam(description = REPOSITORY) String repository,
            @McpToolParam(description = "The new branch's name.") String branch,
            @McpToolParam(description = "The branch to start from, or a full commit SHA.") String from) {
        return write(GITHUB_CREATE_BRANCH, repository, branch, idempotencyKey,
                caller -> githubService.createBranch(caller, repository, branch, from));
    }

    @PreAuthorize(SIGNED_IN)
    @McpTool(name = GITHUB_CREATE_TAG, description = "Creates a lightweight tag on a branch's latest commit or on a given commit.")
    public GithubWriteResult createTag(
            @McpToolParam(description = IDEMPOTENCY_KEY) String idempotencyKey,
            @McpToolParam(description = REPOSITORY) String repository,
            @McpToolParam(description = "The new tag's name.") String tag,
            @McpToolParam(description = "The branch whose latest commit to tag, or a full commit SHA.") String target) {
        return write(GITHUB_CREATE_TAG, repository, tag, idempotencyKey,
                caller -> githubService.createTag(caller, repository, tag, target));
    }

    @PreAuthorize(SIGNED_IN)
    @McpTool(name = GITHUB_CREATE_RELEASE, description = "Publishes a release for a tag that already exists.")
    public GithubWriteResult createRelease(
            @McpToolParam(description = IDEMPOTENCY_KEY) String idempotencyKey,
            @McpToolParam(description = REPOSITORY) String repository,
            @McpToolParam(description = "The existing tag.") String tag,
            @McpToolParam(description = "The release's title.") String title,
            @McpToolParam(description = "The release notes, as Markdown.") String description) {
        return write(GITHUB_CREATE_RELEASE, repository, tag, idempotencyKey,
                caller -> githubService.createRelease(caller, repository, tag, title, description));
    }

    // --- deletes -------------------------------------------------------------------------------------------

    @PreAuthorize(SIGNED_IN)
    @McpTool(name = GITHUB_DELETE_BRANCH, description = "Deletes a branch.")
    public GithubWriteResult deleteBranch(
            @McpToolParam(description = IDEMPOTENCY_KEY) String idempotencyKey,
            @McpToolParam(description = REPOSITORY) String repository,
            @McpToolParam(description = "The branch to delete.") String branch) {
        return write(GITHUB_DELETE_BRANCH, repository, branch, idempotencyKey,
                caller -> githubService.deleteBranch(caller, repository, branch));
    }

    @PreAuthorize(SIGNED_IN)
    @McpTool(name = GITHUB_DELETE_TAG, description = "Deletes a tag.")
    public GithubWriteResult deleteTag(
            @McpToolParam(description = IDEMPOTENCY_KEY) String idempotencyKey,
            @McpToolParam(description = REPOSITORY) String repository,
            @McpToolParam(description = "The tag to delete.") String tag) {
        return write(GITHUB_DELETE_TAG, repository, tag, idempotencyKey,
                caller -> githubService.deleteTag(caller, repository, tag));
    }

    @PreAuthorize(SIGNED_IN)
    @McpTool(name = GITHUB_DELETE_RELEASE, description = "Deletes a release. Its tag stays.")
    public GithubWriteResult deleteRelease(
            @McpToolParam(description = IDEMPOTENCY_KEY) String idempotencyKey,
            @McpToolParam(description = REPOSITORY) String repository,
            @McpToolParam(description = "The release's id, from github_list_releases.") Long releaseId) {
        return write(GITHUB_DELETE_RELEASE, repository, "release " + releaseId, idempotencyKey,
                caller -> githubService.deleteRelease(caller, repository, releaseId));
    }

    private GithubWriteResult write(String action, String repository, String target, String idempotencyKey,
                                    Function<CallerIdentity, GithubWriteResult> write) {
        CallerIdentity caller = CallerIdentity.requireCurrent();
        String outcome = "failed";

        try {
            GithubWriteResult result = idempotencyStore.once(caller, idempotencyKey, () -> write.apply(caller));
            outcome = result.replayed() ? "replayed" : "ok";
            return result;
        } catch (GithubFailureException failure) {
            outcome = failure.outcome().name().toLowerCase(Locale.ROOT);
            throw failure;
        } finally {
            auditLog.info("action={} user={} repository=\"{}\" target=\"{}\" outcome={}",
                    action, caller.userId(), auditValue(repository), auditValue(target), outcome);
        }
    }

    /** Callers choose these values, so none may start a new line or close its quotes. */
    private static String auditValue(String value) {
        return StringUtils.abbreviate(
                StringUtils.defaultString(value).replaceAll("[\\p{Cntrl}\\u0085\\u2028\\u2029\"]", ""), MAX_AUDIT_VALUE);
    }
}
