// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.oliviadb.client.OliviaDbClient;
import java.util.List;

/**
 * A typed client over HTTP. It adds the change stream's batches ({@link #watch}), which only HTTP
 * has; over the native protocol use {@link NativeDb}, whose watch streams. The generated code has
 * a subclass of each for a profile that grants a watch.
 */
public class HttpDb extends Db {
    /** Creates an HTTP-backed typed database facade wrapping {@code client}. */
    public HttpDb(OliviaDbClient client) {
        super(client);
    }

    /** The change stream under the paths, as batches: {@code watch(...).from("start").limit(100).send()}. */
    @SafeVarargs
    public final <C> WatchReq<C> watch(CanWatch<C>... paths) {
        return new WatchReq<>(conn(), List.of(paths));
    }
}
