// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * A comparison in a condition ({@code where} or {@code after} of a write): any of {@code eq}, {@code ne}, {@code
 * gt}, {@code ge}, {@code lt}, {@code le}; a member that is null is not part of it. At least one is needed.
 *
 * @param eq equal to
 * @param ne not equal to
 * @param gt greater than
 * @param ge greater than or equal to
 * @param lt less than
 * @param le less than or equal to
 * @param <T> the field's type
 */
public record Cmp<T>(T eq, T ne, T gt, T ge, T lt, T le) {
    /**
     * Equal to {@code v}.
     *
     * @param v the value
     * @param <T> the field's type
     * @return the comparison
     */
    public static <T> Cmp<T> eq(T v) {
        return new Cmp<>(v, null, null, null, null, null);
    }

    /**
     * At least {@code v}.
     *
     * @param v the value
     * @param <T> the field's type
     * @return the comparison
     */
    public static <T> Cmp<T> ge(T v) {
        return new Cmp<>(null, null, null, v, null, null);
    }

    /**
     * Greater than {@code v}.
     *
     * @param v the value
     * @param <T> the field's type
     * @return the comparison
     */
    public static <T> Cmp<T> gt(T v) {
        return new Cmp<>(null, null, v, null, null, null);
    }

    /**
     * At most {@code v}.
     *
     * @param v the value
     * @param <T> the field's type
     * @return the comparison
     */
    public static <T> Cmp<T> le(T v) {
        return new Cmp<>(null, null, null, null, null, v);
    }

    /**
     * Less than {@code v}.
     *
     * @param v the value
     * @param <T> the field's type
     * @return the comparison
     */
    public static <T> Cmp<T> lt(T v) {
        return new Cmp<>(null, null, null, null, v, null);
    }

    /**
     * The comparison on the wire.
     *
     * @param c the field's codec
     * @return the object, never empty
     */
    public ObjectNode encode(Codec<T> c) {
        var m = JsonNodeFactory.instance.objectNode();
        if (eq != null) {
            m.set("eq", c.encode(eq));
        }
        if (ne != null) {
            m.set("ne", c.encode(ne));
        }
        if (gt != null) {
            m.set("gt", c.encode(gt));
        }
        if (ge != null) {
            m.set("ge", c.encode(ge));
        }
        if (lt != null) {
            m.set("lt", c.encode(lt));
        }
        if (le != null) {
            m.set("le", c.encode(le));
        }
        if (m.isEmpty()) {
            throw new WireException("a comparison has at least one of eq, ne, gt, ge, lt, le");
        }
        return m;
    }
}
