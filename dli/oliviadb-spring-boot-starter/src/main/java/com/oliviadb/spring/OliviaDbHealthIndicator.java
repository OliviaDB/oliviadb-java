// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring;

import java.io.File;
import org.springframework.boot.health.contributor.AbstractHealthIndicator;
import org.springframework.boot.health.contributor.Health;

/**
 * The store: up while its directory exists and is writable, with the free space; down
 * otherwise.
 */
public class OliviaDbHealthIndicator extends AbstractHealthIndicator {
    private final File dir;

    /** Creates a health indicator checking the accessibility of store directory {@code dataDir}. */
    public OliviaDbHealthIndicator(String dataDir) {
        this.dir = new File(dataDir);
    }

    @Override
    protected void doHealthCheck(Health.Builder b) {
        b.withDetail("dataDir", dir.getPath());
        if (!dir.isDirectory() || !dir.canWrite()) {
            b.down().withDetail("reason", "the store directory is missing or not writable");
            return;
        }
        b.up().withDetail("freeBytes", dir.getUsableSpace());
    }
}
