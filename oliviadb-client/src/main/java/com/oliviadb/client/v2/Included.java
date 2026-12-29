// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import com.oliviadb.client.OliviaDbException;
import java.util.Collections;
import java.util.Map;
import java.util.Optional;

/**
 * A page and the nodes a reference field of its items names ({@code V2Db.include}).
 *
 * @param page the page
 * @param targets the targets that were read, by the reference's text
 * @param failed the targets whose own read failed (forbidden, not found), by the reference's text
 * @param oneState whether the page and the targets are of one state
 * @param <T> the item type
 * @param <R> the target's read type
 */
public record Included<T, R>(
        Page<T> page, Map<String, R> targets, Map<String, OliviaDbException> failed, boolean oneState) {
    /** Wraps {@code targets} and {@code failed} in unmodifiable map views. */
    public Included {
        targets = Collections.unmodifiableMap(targets);
        failed = Collections.unmodifiableMap(failed);
    }

    /**
     * The target a reference names.
     *
     * @param ref the reference; may be null
     * @return the target; empty when the reference is null or its target is in {@code failed}
     */
    public Optional<R> get(Ref<?> ref) {
        return ref == null ? Optional.empty() : Optional.ofNullable(targets.get(ref.text()));
    }

    /**
     * The target of an optional reference.
     *
     * @param ref the reference of an optional field
     * @return the target; empty when unset or in {@code failed}
     */
    public Optional<R> get(Optional<? extends Ref<?>> ref) {
        return ref.flatMap(x -> Optional.ofNullable(targets.get(x.text())));
    }
}
