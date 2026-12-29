// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

/** A read through the repository of one case found a node of another (spec sdk-model.md 1.5). */
public final class OtherCaseException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final String path;
    private final String member;

    OtherCaseException(String path, String asked, String member) {
        super(path + ": asked for a " + asked + ", the node is of case " + member);
        this.path = path;
        this.member = member;
    }

    /** Returns the slash-separated path of the node carrying the unexpected variant case. */
    public String path() {
        return path;
    }

    /** The case the node is. */
    public String member() {
        return member;
    }
}
