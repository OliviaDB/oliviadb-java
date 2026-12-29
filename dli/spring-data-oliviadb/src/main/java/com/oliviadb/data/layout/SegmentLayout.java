// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.layout;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/**
 * The record layout a Java segment type defines, as a copybook does ({@code spec/schema.md}
 * section 4.1, "Layout"): the node type, its length, its fields (number, name, offset,
 * length, encoding, decimal places, sign) and its REDEFINES variants. Segments written
 * through the mapping are written with exactly this layout. Its identity is the SHA-256 of
 * its canonical JSON form ({@link #canonicalJson}), which holds the bytes' description only:
 * two classes with the same fields at the same places have the same layout whatever their
 * Java names, and any change of a field's place, length, encoding or variant gives another.
 */
public interface SegmentLayout {
    /** The node type (segment name). */
    String nodeType();

    /** The DBD the node type belongs to. */
    String database();

    /** Fixed byte length of the segment layout. */
    int length();

    /** The fields present in every variant, in offset order. */
    List<LayoutField> fields();

    /** REDEFINES variants defined on this segment layout, in declaration order. */
    List<LayoutVariant> variants();

    /** Where the layout comes from: {@code java} and the class name (not part of the identity). */
    String sourceKind();

    /** Fully qualified Java class name that produced this layout. */
    String sourceName();

    /**
     * The canonical JSON form: object keys sorted, no insignificant white space; members
     * {@code fields}, {@code ims} ({@code {"dbd": ...}}), {@code length}, {@code node_type},
     * {@code variants} (each {@code discriminator}, {@code fields}, {@code values}); each
     * field {@code encoding}, {@code length}, {@code name}, {@code number}, {@code offset},
     * and {@code scale} and {@code signed} for numeric encodings; strings escaped for quote,
     * backslash and control characters only. The {@code source} is left out (see
     * {@link #registrationJson}).
     */
    String canonicalJson();

    /**
     * The canonical form with {@code source} ({@code kind}, {@code name}, {@code text}) added:
     * what a call site gives the registry (spec {@code schema.md} 4.2; the text is kept as
     * metadata and is not part of the layout's identity).
     */
    String registrationJson();

    /** SHA-256 of the canonical JSON (UTF-8), lower-case hexadecimal. */
    default String contentHash() {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256")
                            .digest(canonicalJson().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The layout's identifier: {@code sha256:} and the content hash. */
    default String id() {
        return "sha256:" + contentHash();
    }

    /**
     * The variant (1-based index into {@link #variants}) segment bytes written with this
     * layout select, or 0 when the layout has no variants or none is selected.
     */
    int variantOf(byte[] segment);
}
