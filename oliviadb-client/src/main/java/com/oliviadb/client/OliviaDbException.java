// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import com.fasterxml.jackson.databind.JsonNode;

/** A problem document (RFC 9457) returned by the server. */
public class OliviaDbException extends RuntimeException {
    private final int status;
    private final String type;
    private final String detail;
    private final boolean retryable;
    private final JsonNode problem;

    public OliviaDbException(int status, JsonNode problem) {
        super(status + " " + problem.path("type").asText("") + ": "
                + problem.path("detail").asText(""));
        this.status = status;
        this.problem = problem;
        this.type = problem.path("type").asText("");
        this.detail = problem.path("detail").asText("");
        this.retryable = problem.path("retryable").asBoolean(false);
    }

    public int status() {
        return status;
    }

    public String type() {
        return type;
    }

    public String detail() {
        return detail;
    }

    public boolean retryable() {
        return retryable;
    }

    public JsonNode problem() {
        return problem;
    }
}
