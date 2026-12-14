// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.otel;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import java.util.function.Supplier;

/**
 * The current OpenTelemetry span as the {@code traceparent} of OliviaDB requests (OliviaDB/oliviadb#111):
 * {@code OliviaDbClient.builder(url).traceparent(OtelTraceparent.current())} (and {@code
 * NativeClient.traceparent(..)}). The server's spans are then children of the caller's current span.
 * The form is W3C Trace Context 3.2 ({@code 00-<trace id>-<span id>-<flags>}).
 */
public final class OtelTraceparent {
    private OtelTraceparent() {}

    /** A source asked for each request: the header of the span current on the calling thread. */
    public static Supplier<String> current() {
        return () -> of(Span.current().getSpanContext());
    }

    /** The header of a span context; {@code null} when it is not valid (no current span). */
    public static String of(SpanContext context) {
        if (!context.isValid()) {
            return null;
        }
        return "00-" + context.getTraceId() + "-" + context.getSpanId() + "-"
                + context.getTraceFlags().asHex();
    }
}
