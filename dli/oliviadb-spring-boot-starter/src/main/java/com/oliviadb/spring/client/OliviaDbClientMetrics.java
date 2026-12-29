// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import com.oliviadb.client.dsl.RequestObserver;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.concurrent.TimeUnit;

/**
 * The typed client's requests as a Micrometer timer {@code oliviadb.client.requests}, tagged with
 * the operation ({@code read}, {@code write}, {@code txn}, {@code lookup}, {@code search}, {@code
 * changes}) and the outcome ({@code ok}, an HTTP status, or {@code error}).
 */
public class OliviaDbClientMetrics implements RequestObserver {
    private final MeterRegistry reg;

    /** Creates a Micrometer request observer recording client request timings and outcomes into {@code reg}. */
    public OliviaDbClientMetrics(MeterRegistry reg) {
        this.reg = reg;
    }

    @Override
    public void request(String operation, String outcome, long nanos) {
        Timer.builder("oliviadb.client.requests")
                .description("Requests of the typed client")
                .tag("operation", operation)
                .tag("outcome", outcome)
                .register(reg)
                .record(nanos, TimeUnit.NANOSECONDS);
    }
}
