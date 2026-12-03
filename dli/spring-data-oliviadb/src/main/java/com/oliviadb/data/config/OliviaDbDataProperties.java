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

    public String getPsbPrefix() {
        return psbPrefix;
    }

    public boolean isRecordLayouts() {
        return recordLayouts;
    }

    public void setRecordLayouts(boolean v) {
        recordLayouts = v;
    }

    public void setPsbPrefix(String v) {
        psbPrefix = v;
    }
}
