// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli.mapping;

/** How a field's bytes encode its value (DBD FIELD TYPE=, COBOL USAGE). */
public enum FieldType {
    /** Characters in the program's character set (TYPE=C, PIC X). */
    CHAR,
    /** Packed decimal (TYPE=P, COMP-3). */
    PACKED,
    /** Zoned decimal (TYPE=Z, numeric DISPLAY). */
    ZONED,
    /** Big-endian two's complement (TYPE=F/H, COMP, BINARY); unsigned when not signed. */
    BINARY,
    /** Bytes as they are (TYPE=X). */
    HEX
}
