// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.otel;

import static org.junit.jupiter.api.Assertions.*;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Scope;
import org.junit.jupiter.api.Test;

/** The ids are the example of W3C Trace Context 3.2.2 (https://www.w3.org/TR/trace-context/#examples-of-http-traceparent-headers). */
class OtelTraceparentTest {
    @Test
    void theCurrentSpanIsTheTraceparent() {
        assertNull(OtelTraceparent.current().get(), "no span: no header");
        SpanContext sc = SpanContext.create(
                "0af7651916cd43dd8448eb211c80319c",
                "b7ad6b7169203331",
                TraceFlags.getSampled(),
                TraceState.getDefault());
        try (Scope ignored = Span.wrap(sc).makeCurrent()) {
            assertEquals(
                    "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01",
                    OtelTraceparent.current().get());
        }
    }
}
