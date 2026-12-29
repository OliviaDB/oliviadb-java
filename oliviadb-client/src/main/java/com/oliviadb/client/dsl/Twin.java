// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

/** How a path names a twin: by its ordinal (stable) or as the n-th with that key now. */
public final class Twin {
    private final String suffix;

    private Twin(String suffix) {
        this.suffix = suffix;
    }

    /** Creates a twin selector addressing a duplicate node by its stable server {@code ordinal}. */
    public static Twin ord(String ordinal) {
        return new Twin("~" + Path.enc(ordinal));
    }

    /**
     * The n-th twin with that key now.
     *
     * @deprecated since 0.7.1: it names another node after a concurrent insert or delete; use {@link #ord}
     */
    @Deprecated(since = "0.7.1")
    public static Twin at(int n) {
        return new Twin("@" + n);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Twin t && t.suffix.equals(suffix);
    }

    @Override
    public int hashCode() {
        return suffix.hashCode();
    }

    @Override
    public String toString() {
        return suffix;
    }

    /** The suffix a twin adds to its level. */
    public String suffix() {
        return suffix;
    }
}
