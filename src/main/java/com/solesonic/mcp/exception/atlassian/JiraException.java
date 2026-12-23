package com.solesonic.mcp.exception.atlassian;

public class JiraException extends RuntimeException {
    private String responseBody;
    private int statusCode;

    public JiraException(String message) {
        super(message);
    }

    public JiraException(String message, String responseBody, int statusCode) {
        super(message);
        this.responseBody = responseBody;
        this.statusCode = statusCode;
    }

    /** The HTTP status Atlassian answered with; 0 when the failure wasn't an HTTP answer. */
    public int getStatusCode() {
        return statusCode;
    }

    public String getResponseBody() {
        return responseBody;
    }
}
