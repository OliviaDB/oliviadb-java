// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

/** How a path names a twin: by its ordinal (stable) or as the n-th with that key now. */
public final class Twin {
    private final String suffix;

    private Twin(String suffix) {
        this.suffix = suffix;
    }

    public static Twin ord(String ordinal) {
        return new Twin("~" + Path.enc(ordinal));
    }

    public static Twin at(int n) {
        return new Twin("@" + n);
    }

    /** The suffix a twin adds to its level. */
    public String suffix() {
        return suffix;
    }
}
