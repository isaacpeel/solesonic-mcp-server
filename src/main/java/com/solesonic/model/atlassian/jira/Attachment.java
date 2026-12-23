package com.solesonic.model.atlassian.jira;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * A file on a Jira issue, as Jira returns it in the issue's {@code attachment} field.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record Attachment(String id, String filename, Long size, String created, String mimeType, User author) {
}
