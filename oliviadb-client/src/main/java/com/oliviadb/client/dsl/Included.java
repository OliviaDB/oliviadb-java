// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.oliviadb.client.OliviaDbException;
import java.util.Map;

/**
 * A page with the targets of one of its reference fields, read at the page's version
 * ({@code Db.ListReq#include}).
 *
 * @param <M> the listed model
 * @param <T> the model the reference names
 * @param page the listing's page
 * @param targets the distinct targets that were read, by the reference's text
 * @param failed the targets whose own read failed (not granted, gone), by the reference's text
 */
public record Included<M, T>(Page<M> page, Map<String, T> targets, Map<String, OliviaDbException> failed) {
    /** The target a reference names, or null for none, for a reference that failed or is not set. */
    public T get(Ref<T> ref) {
        return targets.get(ref.text());
    }
}
