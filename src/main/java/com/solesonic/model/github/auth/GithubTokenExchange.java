package com.solesonic.model.github.auth;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.UUID;

/**
 * Request body for {@code POST /broker/github/token}.
 */
public record GithubTokenExchange(@JsonProperty("subject_token") UUID subjectToken) {
}
