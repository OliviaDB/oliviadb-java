// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.oliviadb.client.NativeTransport;
import java.util.List;

/**
 * A typed client over the native protocol (a {@link com.oliviadb.client.NativeClient} or a {@link
 * com.oliviadb.client.NativePool}). It adds the change stream ({@link #watch}), which the native
 * protocol streams; over HTTP use {@link HttpDb}, whose watch reads batches.
 */
public class NativeDb extends Db {
    /** Creates a native-protocol typed database facade wrapping {@code client}. */
    public NativeDb(NativeTransport client) {
        super(client);
    }

    /** The change stream under the paths: {@code watch(...).from("start").stream()}. */
    @SafeVarargs
    public final <C> StreamReq<C> watch(CanWatch<C>... paths) {
        return new StreamReq<>(conn(), List.of(paths));
    }
}
