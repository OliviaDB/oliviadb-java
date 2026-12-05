// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import com.oliviadb.client.NativeClient;
import com.oliviadb.client.OliviaDbClient;
import org.springframework.boot.health.contributor.AbstractHealthIndicator;
import org.springframework.boot.health.contributor.Health;

/**
 * The server: up when its {@code GET /readyz} answers 200 (spec openapi, "ready"), down otherwise;
 * with only a native connection, up while the connection is open.
 */
public class OliviaDbClientHealthIndicator extends AbstractHealthIndicator {
    private final OliviaDbClient http;
    private final NativeClient nat;

    public OliviaDbClientHealthIndicator(OliviaDbClient http, NativeClient nat) {
        this.http = http;
        this.nat = nat;
    }

    @Override
    protected void doHealthCheck(Health.Builder b) {
        if (nat != null) {
            b.withDetail("native", nat.isClosed() ? "closed" : "open");
        }
        if (http != null) {
            http.request("GET", "/readyz", null);
            b.withDetail("readyz", 200);
        }
        if (nat != null && nat.isClosed()) {
            b.down();
            return;
        }
        b.up();
    }
}
