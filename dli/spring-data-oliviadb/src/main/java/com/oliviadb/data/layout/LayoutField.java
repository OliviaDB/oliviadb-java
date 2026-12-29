// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.layout;

import com.oliviadb.dli.mapping.FieldType;

/**
 * One field of a {@link SegmentLayout}: its number (1-based, in offset order over all the
 * layout's fields, variant fields included), name (DBD field or copybook item), 0-based
 * offset, length, encoding ({@code spec/schema.md} 4.1: {@code char(ccsid)}, {@code zoned},
 * {@code packed}, {@code binary-be}, {@code binary-le}, {@code bytes}), and decimal places
 * and sign for numeric encodings.
 */
public record LayoutField(
        int number, String name, int offset, int length, FieldType type, String encoding, int scale, boolean signed) {
    /** Returns {@code true} when {@link #type()} is a numeric encoding ({@code PACKED}, {@code ZONED}, or {@code BINARY}). */
    public boolean numeric() {
        return type == FieldType.PACKED || type == FieldType.ZONED || type == FieldType.BINARY;
    }
}
