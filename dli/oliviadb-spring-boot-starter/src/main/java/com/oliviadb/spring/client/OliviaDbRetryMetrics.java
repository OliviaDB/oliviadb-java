// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import com.oliviadb.client.NativePool;
import com.oliviadb.client.OliviaDbClient;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Counts the client's resends and reconnects (OliviaDB/oliviadb#111): {@code oliviadb.client.retries}
 * tagged with the route template ({@code /v1/aggregates/Customer/{key}}: never a key) and {@code
 * oliviadb.client.reconnects} tagged with the outcome ({@code connected} or {@code failed}).
 */
public class OliviaDbRetryMetrics implements OliviaDbClientCustomizer {
    private final MeterRegistry reg;

    /** Creates a client customizer recording HTTP retry and failover metrics into {@code reg}. */
    public OliviaDbRetryMetrics(MeterRegistry reg) {
        this.reg = reg;
    }

    @Override
    public void customize(OliviaDbClient.Builder builder) {
        builder.onRetry(e -> reg.counter("oliviadb.client.retries", "route", e.pathTemplate(), "method", e.method())
                .increment());
    }

    @Override
    public void customize(NativePool pool) {
        pool.onReconnect(
                e -> reg.counter("oliviadb.client.reconnects", "outcome", e.connected() ? "connected" : "failed")
                        .increment());
    }
}
