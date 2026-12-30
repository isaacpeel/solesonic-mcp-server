package com.solesonic.model.github;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * The parts of GitHub's REST API bodies that the {@code github_*} tools use.
 */
public final class GithubApi {

    private GithubApi() {
    }

    public record User(String login) {
    }

    /** Anything GitHub describes by its commit: a pull request's head, a branch or a tag. */
    public record Sha(String sha) {
    }

    public record PullRequest(Integer number, String title, User user, String state, Boolean draft, Boolean merged,
                              Sha head, @JsonProperty("created_at") String createdAt) {
    }

    /** GitHub leaves {@code patch} out for a binary file, and for a diff that it finds too large. */
    public record ChangedFile(String filename, @JsonProperty("previous_filename") String previousFilename, String status,
                              Integer additions, Integer deletions, String patch) {
    }

    public record Review(User user, String state) {
    }

    public record Repository(@JsonProperty("full_name") String fullName, String visibility, Boolean archived,
                             @JsonProperty("default_branch") String defaultBranch) {
    }

    public record CommitAuthor(String name, String date) {
    }

    public record CommitDetails(String message, CommitAuthor author) {
    }

    public record Commit(String sha, CommitDetails commit) {
    }

    /** GitHub sends at most 250 commits and 300 files. */
    public record Compared(@JsonProperty("total_commits") Integer totalCommits, List<Commit> commits,
                           List<ChangedFile> files) {
    }

    public record SearchCount(@JsonProperty("total_count") Long totalCount) {
    }

    public record NamedRef(String name, Sha commit) {
    }

    public record GitRef(Sha object) {
    }

    /** {@code type} is file, symlink or submodule. A file over 1 MB comes without its content. */
    public record Contents(String type, String encoding, String content) {
    }

    /** {@code type} is blob for a file, tree for a directory or commit for a submodule. */
    public record TreeEntry(String path, String type) {
    }

    public record Tree(List<TreeEntry> tree, Boolean truncated) {
    }

    public record Release(Long id, @JsonProperty("tag_name") String tagName, String name,
                          @JsonProperty("html_url") String htmlUrl, Boolean draft) {
    }

    public record CreatedReview(@JsonProperty("html_url") String htmlUrl) {
    }

    public record NewPullRequest(String title, String head, String base, String body) {
    }

    public record CreatedPullRequest(Integer number, @JsonProperty("html_url") String htmlUrl) {
    }

    public record NewReview(@JsonProperty("commit_id") String commitId, String event, String body) {
    }

    public record Merge(@JsonProperty("merge_method") String mergeMethod, String sha) {
    }

    public record NewRef(String ref, String sha) {
    }

    public record NewRelease(@JsonProperty("tag_name") String tagName, String name, String body) {
    }

    /** {@code errors} holds plain strings or objects with a {@code message}, {@code field} and {@code code}. */
    public record ErrorBody(String message,
                            @JsonFormat(with = JsonFormat.Feature.ACCEPT_SINGLE_VALUE_AS_ARRAY) List<Object> errors) {
    }
}
