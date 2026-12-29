// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import com.oliviadb.client.NativePool;
import com.oliviadb.client.NativeTransport;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import org.springframework.boot.health.contributor.AbstractHealthIndicator;
import org.springframework.boot.health.contributor.Health;

/**
 * Checks HTTP readiness and authenticated catalog access (OpenAPI, "ready" and "data_catalog"); a key that
 * may not read the catalog (403) leaves it unchecked.
 * A configured native pool must also have an authenticated connection (reconnecting if needed).
 */
public class OliviaDbClientHealthIndicator extends AbstractHealthIndicator {
    private final OliviaDbClient http;
    private final NativeTransport nat;

    /** Creates a health indicator probing the configured HTTP and/or native client connection. */
    public OliviaDbClientHealthIndicator(OliviaDbClient http, NativeTransport nat) {
        this.http = http;
        this.nat = nat;
    }

    @Override
    protected void doHealthCheck(Health.Builder b) {
        if (nat instanceof NativePool pool) {
            pool.connect();
        }
        if (nat != null) {
            b.withDetail("native", nat.isClosed() ? "closed" : "open");
        }
        if (http != null) {
            http.request("GET", "/readyz", null);
            b.withDetail("readyz", 200);
            try {
                http.catalog();
            } catch (OliviaDbException.ForbiddenException noRead) {
                // A key without read is a working key (a service that only writes): the catalog is not its
                // readiness, /readyz and the native connection are (OliviaDB/oliviadb#1155).
                b.withDetail("httpCatalogStatus", noRead.status())
                        .withDetail("catalog", "not checked: the key has no read scope");
            } catch (OliviaDbException failure) {
                b.down().withDetail("httpCatalogStatus", failure.status());
                return;
            }
        }
        if (nat != null && nat.isClosed()) {
            b.down();
            return;
        }
        b.up();
    }
}
