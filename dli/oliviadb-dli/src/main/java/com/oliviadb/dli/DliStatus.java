// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

/** A DL/I status code as the PCB shows it ("  " for a successful call). */
public record DliStatus(String code) {
    public static final DliStatus OK = new DliStatus("  ");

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
