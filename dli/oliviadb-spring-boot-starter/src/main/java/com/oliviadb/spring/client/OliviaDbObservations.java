// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import com.oliviadb.client.dsl.RequestInstrumentation;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;

/**
 * The typed client's requests as Micrometer observations {@code oliviadb.client.request}
 * (OliviaDB/oliviadb#111), tagged with the operation ({@code read}, {@code write}, {@code txn},
 * {@code lookup}, {@code search}, {@code changes}) and, when it ends, the outcome ({@code ok}, an
 * HTTP status or {@code error}). The observation is current while the request is sent, so a
 * handler that makes spans (Micrometer Tracing) parents them to the caller's span and a trace
 * context source ({@code OtelTraceparent}) sees it; it carries no key or path.
 */
public class OliviaDbObservations implements RequestInstrumentation {
    /** The observation's name. */
    public static final String NAME = "oliviadb.client.request";

    private final ObservationRegistry registry;

    /** Creates Micrometer Observation instrumentation for typed client requests using {@code registry}. */
    public OliviaDbObservations(ObservationRegistry registry) {
        this.registry = registry;
    }

    @Override
    public Started start(String operation) {
        Observation o = Observation.createNotStarted(NAME, registry)
                .contextualName("oliviadb " + operation)
                .lowCardinalityKeyValue("operation", operation)
                .start();
        return new Started() {
            @Override
            public Scope makeCurrent() {
                Observation.Scope s = o.openScope();
                return s::close;
            }

            @Override
            public void end(String outcome, Throwable error) {
                o.lowCardinalityKeyValue("outcome", outcome);
                if (error != null) {
                    o.error(error);
                }
                o.stop();
            }
        };
    }
}
