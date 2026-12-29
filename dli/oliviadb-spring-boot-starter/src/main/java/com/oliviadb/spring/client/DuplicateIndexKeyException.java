// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import com.oliviadb.client.OliviaDbException;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;

/**
 * A write that a unique index refused (409 with the {@code index} member: another node has the
 * key). It is a {@link DuplicateKeyException}, so code that catches that still catches it; this one
 * says which index and which node (the problem document's {@code index} and {@code existing},
 * core {@code docs/network-api.md}, "Problem documents"). A 409 without an index (a node that
 * already exists at the path, a delete that a reference restricts) is a plain {@code
 * DuplicateKeyException}. OliviaDB/oliviadb#249.
 */
public class DuplicateIndexKeyException extends DuplicateKeyException {
    private final transient OliviaDbException cause;

    /** Creates a duplicate-index-key exception wrapping the HTTP 409 {@code cause}. */
    public DuplicateIndexKeyException(String message, OliviaDbException cause) {
        super(message, cause);
        this.cause = cause;
    }

    /** The unique index that refused the write. */
    public String index() {
        return cause.index().orElseThrow();
    }

    /** The path of the node that already has the key, when the server names it. */
    public Optional<String> existingPath() {
        return cause.existing();
    }
}
