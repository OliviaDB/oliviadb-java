// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.otel;

import com.oliviadb.client.dsl.RequestInstrumentation;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;

/**
 * A client span for each request of a typed {@code Db} (OliviaDB/oliviadb#111): {@code
 * db.instrument(new OtelRequestInstrumentation(openTelemetry))}. The span is named {@code oliviadb
 * <operation>} ({@code read}, {@code write}, {@code txn}, {@code lookup}, {@code search}, {@code
 * changes}), is a child of the span current on the calling thread, is current while the request is
 * sent (so {@link OtelTraceparent#current()} hands the server this span, and the server's spans
 * become its children) and ends with the request: status error and the exception recorded when it
 * failed. Attributes: {@code db.system.name=oliviadb}, {@code db.operation.name}, {@code
 * oliviadb.outcome}. A key or path is never an attribute.
 *
 * {@snippet :
 * import com.oliviadb.client.OliviaDbClient;
 * import com.oliviadb.client.dsl.Db;
 * import com.oliviadb.otel.OtelRequestInstrumentation;
 * import java.net.URI;
 * try (OliviaDbClient client = OliviaDbClient.builder(URI.create("https://localhost:8443"))
 *         .apiKey("dev-key")
 *         .build()) {
 *     Db db = new Db(client).instrument(OtelRequestInstrumentation.global());
 *     System.out.println(db);
 * }
 * }
 */
public final class OtelRequestInstrumentation implements RequestInstrumentation {
    private final Tracer tracer;

    /** Creates request instrumentation using the {@code com.oliviadb.client} tracer from {@code openTelemetry}. */
    public OtelRequestInstrumentation(OpenTelemetry openTelemetry) {
        this.tracer = openTelemetry.getTracer("com.oliviadb.client");
    }

    /** Over {@link GlobalOpenTelemetry}. */
    public static OtelRequestInstrumentation global() {
        return new OtelRequestInstrumentation(GlobalOpenTelemetry.get());
    }

    @Override
    public Started start(String operation) {
        Span span = tracer.spanBuilder("oliviadb " + operation)
                .setSpanKind(SpanKind.CLIENT)
                .setAttribute("db.system.name", "oliviadb")
                .setAttribute("db.operation.name", operation)
                .startSpan();
        return new Started() {
            @Override
            public Scope makeCurrent() {
                io.opentelemetry.context.Scope s = span.makeCurrent();
                return s::close;
            }

            @Override
            public void end(String outcome, Throwable error) {
                span.setAttribute("oliviadb.outcome", outcome);
                if (!"ok".equals(outcome)) {
                    span.setStatus(StatusCode.ERROR);
                }
                if (error != null) {
                    span.recordException(error);
                }
                span.end();
            }
        };
    }
}
