// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** {@code oliviadb.data.*} settings. */
@ConfigurationProperties("oliviadb.data")
public class OliviaDbDataProperties {
    /**
     * The generated program's PSB names are this prefix and A (read-write) or G (read-only):
     * 1 to 7 characters, not the name of a PSB of the library.
     */
    private String psbPrefix = "OLVSD";

    /** Record the writer's layout (the class's, registered in the store) with every segment version written. */
    private boolean recordLayouts = true;

    /** Returns the prefix for generated PSB names (1 to 7 IMS name characters). */
    public String getPsbPrefix() {
        return psbPrefix;
    }

    /** Returns whether writer layouts are automatically registered with the DL/I system before writes. */
    public boolean isRecordLayouts() {
        return recordLayouts;
    }

    /** Sets whether writer layouts are automatically registered before writes. */
    public void setRecordLayouts(boolean v) {
        recordLayouts = v;
    }

    /** Sets the prefix for generated PSB names. */
    public void setPsbPrefix(String v) {
        psbPrefix = v;
    }
}
