// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

/**
 * A reference field ({@code ref T}). Its {@link #text} is the target's <em>key</em>, not its path:
 * the key parts of each level below where the reference starts, the levels separated by {@code /}
 * (core {@code docs/network-api.md}, "References": {@code ref Merchant} is the merchant's key,
 * {@code C1} for {@code Customer/C1}, not {@code Customer/C1}). A text with the type name in it is
 * refused by the server (422, "names 1 level(s), 2 given").
 *
 * <p>Make one from a typed path, so that the type is checked and the text is the key:
 * {@code Ref.to(Customer.key("C1"))}. Follow one with the generated {@code of}, which gives the
 * typed path (and so only compiles where the profile grants a read): {@code
 * db.get(Customer.of(account.customer()))}. {@code new Ref<>("C1")} stays for tools that hold the
 * text.
 *
 * @param <T> the model of the target
 * @param text the target's key, levels separated by {@code /} ({@code ""}: none)
 */
public record Ref<T>(String text) {
    public boolean isNone() {
        return text.isEmpty();
    }

    /**
     * The reference to the node a typed path names: the key part of each of its levels. The path
     * is read from its text ({@code Customer/C1/Note/~02} gives {@code C1/~02}); a path that
     * names a collection (an odd number of segments) is refused.
     */
    public static <T> Ref<T> to(NodePath<T> target) {
        String[] seg = target.path().text().split("/", -1);
        if (seg.length % 2 != 0) {
            throw new IllegalArgumentException(target.path().text() + ": a reference names a node, not a listing");
        }
        StringBuilder b = new StringBuilder();
        for (int i = 1; i < seg.length; i += 2) {
            if (b.length() > 0) {
                b.append('/');
            }
            b.append(seg[i]);
        }
        return new Ref<>(b.toString());
    }
}
