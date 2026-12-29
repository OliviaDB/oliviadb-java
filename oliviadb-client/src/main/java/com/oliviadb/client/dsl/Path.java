// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * A path of the network API, built level by level; key parts are percent-encoded and joined by
 * {@code ,}, a twin's ordinal follows {@code ~} ({@code spec/path-keys.md}).
 */
public final class Path {
    private final String text;
    /** The model the decoder made with this path (#557); not part of the path's value. */
    private volatile java.lang.ref.WeakReference<Object> readAs;

    private Path(String text) {
        this.text = text;
    }

    /** Percent-encoding of a path level or a query value. */
    public static String enc(String s) {
        StringBuilder o = new StringBuilder();
        for (byte b : s.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xff;
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || "-._:".indexOf(c) >= 0) {
                o.append((char) c);
            } else {
                o.append('%').append(String.format("%02X", c));
            }
        }
        return o.toString();
    }

    /** A level from key parts: each a value of its type, encoded, joined by {@code ,}. */
    public static String levelOf(Object... parts) {
        List<String> p = new ArrayList<>();
        for (Object x : parts) {
            String text = enc(Values.keyText(x));
            if (text.isEmpty()) {
                throw com.oliviadb.client.internal.Refusals.emptyKey("a path");
            }
            p.add(text);
        }
        return String.join(",", p);
    }

    /** A path as the network API writes it (already encoded), as an answer names a node's: {@code Customer/C9/Note/~02}. */
    public static Path of(String encoded) {
        if (encoded.isEmpty()) {
            throw new IllegalArgumentException("an empty path");
        }
        return new Path(encoded);
    }

    /** Creates a root path for aggregate type {@code aggregate}. */
    public static Path root(String aggregate) {
        return new Path(enc(aggregate));
    }

    /** A node's level: its key parts. */
    public Path key(Object... parts) {
        return level(levelOf(parts));
    }

    /** A twin by its ordinal, on the level just given (or alone for a type without a key). */
    public Path ordinal(String ord) {
        return new Path(text + "~" + enc(ord));
    }

    /** A child type's level. */
    public Path child(String type) {
        return new Path(text + "/" + enc(type));
    }

    /** A level given as its encoded text. */
    public Path level(String encoded) {
        return new Path(text + "/" + encoded);
    }

    /**
     * Refuses a path that does not name what a generated path class stands for: the type names of
     * its levels joined by {@code /} must be {@code typePath} ({@code Customer/Account}), and it must
     * name a node (an even number of segments) or a listing (an odd number), as {@code node} says.
     *
     * @throws IllegalArgumentException with the path and what was expected
     */
    public Path requireType(String typePath, boolean node) {
        String[] seg = text.split("/", -1);
        StringBuilder types = new StringBuilder();
        for (int i = 0; i < seg.length; i += 2) {
            if (types.length() > 0) {
                types.append('/');
            }
            types.append(seg[i]);
        }
        if (!typePath.contentEquals(types) || (seg.length % 2 == 0) != node) {
            throw new IllegalArgumentException(text + ": not " + (node ? "a node" : "a listing") + " of " + typePath);
        }
        return this;
    }

    /**
     * Refuses a path whose last level is not the one these key parts make: a typed path taken from
     * a request body must not name another node of the same type (OliviaDB/oliviadb#343). A twin's
     * ordinal ({@code ~n}) may follow the level.
     *
     * @throws IllegalArgumentException with the path and the key the model holds
     */
    public Path requireKey(Object... parts) {
        String want = levelOf(parts);
        String last = text.substring(text.lastIndexOf('/') + 1);
        if (!last.equals(want) && !last.startsWith(want + "~")) {
            throw new IllegalArgumentException(
                    text + ": not the path of the node the model holds (its key is " + want + ")");
        }
        return this;
    }

    /** Called once by the decoder with the model it made with this path. */
    void readAs(Object model) {
        readAs = new java.lang.ref.WeakReference<>(model);
    }

    /**
     * What a generated {@code node()} calls first: refuses a path that is not the one {@code model}
     * itself was read with, so a model built or copied by the program (the path of another record in
     * it) is not written to that record (OliviaDB/oliviadb#557). {@code handle} names the typed path
     * to use instead.
     *
     * @throws IllegalStateException with the path, the type and the handle
     */
    public Path requireReadAs(Object model, String typeName, String handle) {
        java.lang.ref.WeakReference<Object> r = readAs;
        if (r == null || r.get() != model) {
            throw new IllegalStateException(text + ": not the path this " + typeName
                    + " model was read with (the program built or copied the model); read the node again, or name it by "
                    + handle);
        }
        return this;
    }

    /** Returns the encoded slash-separated path text sent on the wire. */
    public String text() {
        return text;
    }

    @Override
    public String toString() {
        return text;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Path p && p.text.equals(text);
    }

    @Override
    public int hashCode() {
        return text.hashCode();
    }
}
