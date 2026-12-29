// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

/** A DL/I status code as the PCB shows it ("  " for a successful call). */
public record DliStatus(String code) {
    /** Successful status code (two blanks, {@code "  "}). */
    public static final DliStatus OK = new DliStatus("  ");

    /** Returns {@code true} when {@link #code()} is two blanks ({@code "  "}). */
    public boolean ok() {
        return "  ".equals(code);
    }

    static DliStatus of(int rc) {
        if (rc == 0) {
            return OK;
        }
        return new DliStatus("" + (char) ((rc >> 8) & 0xFF) + (char) (rc & 0xFF));
    }

    @Override
    public String toString() {
        return ok() ? "blank" : code;
    }
}
