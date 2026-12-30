package com.solesonic.model.github;

import java.util.List;

/**
 * What the {@code github_*} tools return.
 */
public final class GithubToolResults {

    private GithubToolResults() {
    }

    /**
     * {@code state} is open, closed or merged. {@code reviewStatus} is changes_requested, approved or none, from each
     * reviewer's latest verdict.
     */
    public record PullRequestDetails(String repository, Integer number, String title, String author, String state,
                                     boolean draft, String headSha, String reviewStatus) {
    }

    public record PullRequestSummary(Integer number, String title, String author, String created) {
    }

    /**
     * {@code patch} is the file's whole diff or null, and {@code patchOmitted} says that it isn't here: GitHub sent none,
     * or the diffs before it reached the size limit. {@code previousPath} is null unless the file was renamed or copied.
     */
    public record PullRequestFile(String path, String previousPath, String status, Integer additions, Integer deletions,
                                  String patch, boolean patchOmitted) {
    }

    /** {@code visibility} is public, private or internal. */
    public record RepositorySummary(String repository, String visibility, boolean archived) {
    }

    /** {@code latestCommit} is null for an empty repository. */
    public record RepositoryState(String repository, String defaultBranch, CommitSummary latestCommit, Long openIssues) {
    }

    public record CommitSummary(String sha, String message, String author, String date) {
    }

    /** A branch or a tag. */
    public record RefSummary(String name, String sha) {
    }

    public record ReleaseSummary(Long id, String tag, String title, String url, boolean draft) {
    }

    /** {@code truncated} is true when GitHub has more items than were read. */
    public record PullRequestList(String repository, List<PullRequestSummary> pullRequests, boolean truncated) {
    }

    public record RepositoryList(List<RepositorySummary> repositories, boolean truncated) {
    }

    public record PullRequestFiles(String repository, Integer number, List<PullRequestFile> files, boolean truncated) {
    }

    /**
     * What {@code head} changed since it left {@code base}. The commits, with their whole messages, may be fewer than
     * {@code totalCommits}; {@code truncated} is true when there may be more files.
     */
    public record Comparison(String repository, String base, String head, Integer totalCommits,
                             List<CommitSummary> commits, List<PullRequestFile> files, boolean truncated) {
    }

    /** {@code ref} is null for the default branch. */
    public record FileList(String repository, String ref, List<String> paths, boolean truncated) {
    }

    /** {@code truncated} is true when the file is longer than {@code text}. */
    public record FileText(String repository, String ref, String path, String text, boolean truncated) {
    }

    public record RefList(String repository, List<RefSummary> refs, boolean truncated) {
    }

    public record ReleaseList(String repository, List<ReleaseSummary> releases, boolean truncated) {
    }

    /** What a write or delete did; {@code replayed} is true when an earlier call with the same key did it. */
    public record GithubWriteResult(String action, String repository, String message, String sha, String url,
                                    Long releaseId, boolean replayed) {

        public GithubWriteResult asReplayed() {
            return new GithubWriteResult(action, repository, message, sha, url, releaseId, true);
        }
    }
}
