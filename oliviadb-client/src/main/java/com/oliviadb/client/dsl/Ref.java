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
 * db.get(Customer.of(account.customer()))}. That {@code of} is the typed key of the target (the
 * generated {@code <Type>Path} of a type with no parent and no twins): Java has no way to derive the
 * path's class from {@code Ref<T>} alone, so the typed key is not a method of the reference, as it is
 * in Rust, TypeScript and Python ({@code ref.key()}); {@link #keyParts} gives the decoded parts.
 * {@code new Ref<>("C1")} stays for tools that hold the text.
 *
 * @param <T> the model of the target
 * @param text the target's key, levels separated by {@code /} (no reference is {@code null}, not
 *     {@code ""})
 */
public record Ref<T>(String text) {
    /**
     * The key parts of the target in order across the levels, decoded (the text holds them
     * percent-encoded, a level's parts joined by {@code ,}): {@code Ref.to(Customer.key("S 1")).keyParts()}
     * is {@code ["S 1"]}, to compare with the target's own key without decoding by hand. An empty
     * reference has none (OliviaDB/oliviadb#344). The text holds key parts only, no type names (a path
     * such as {@code Merchant/M1} is not a reference text: {@link #to} makes one from it). A text with
     * a bad percent escape is a {@link DecodeException}, as the other texts the generated code cannot
     * read (OliviaDB/oliviadb#572).
     *
     * @throws DecodeException when a part is not valid percent-encoded UTF-8
     */
    public java.util.List<String> keyParts() {
        if (text.isEmpty()) {
            return java.util.List.of();
        }
        java.util.List<String> parts = new java.util.ArrayList<>();
        for (String level : text.split("/", -1)) {
            for (String part : level.split(",", -1)) {
                try {
                    // ISO-8859-1 maps each escaped byte to one char, so the bytes come back as they were
                    // and can be checked: URLDecoder alone would replace what is not UTF-8 (#572).
                    byte[] raw = part.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    byte[] bytes = java.net.URLDecoder.decode(
                                    new String(raw, java.nio.charset.StandardCharsets.ISO_8859_1).replace("+", "%2B"),
                                    java.nio.charset.StandardCharsets.ISO_8859_1)
                            .getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
                    parts.add(java.nio.charset.StandardCharsets.UTF_8
                            .newDecoder()
                            .decode(java.nio.ByteBuffer.wrap(bytes))
                            .toString());
                } catch (IllegalArgumentException e) {
                    throw new DecodeException("reference \"" + text + "\": " + e.getMessage());
                } catch (java.nio.charset.CharacterCodingException e) {
                    throw new DecodeException("reference \"" + text + "\": its escaped bytes are not UTF-8");
                }
            }
        }
        return java.util.List.copyOf(parts);
    }

    /**
     * Whether the text is empty, the old spelling of "no reference".
     *
     * @deprecated no reference is {@code null} (an optional field the server wrote as null, or a
     *     field the JSON left out); a required reference is never {@code ""} (the server refuses
     *     it). An empty text is still read, and still reports true here.
     */
    @Deprecated(since = "0.6.0")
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
