package com.solesonic.model.github.auth;

/**
 * The broker's answer. It also says when the token expires, which isn't read: tokens are never kept here.
 */
public record GithubTokenResponse(String accessToken) {

    @Override
    public String toString() {
        return "GithubTokenResponse[accessToken=<redacted>]";
    }
}
