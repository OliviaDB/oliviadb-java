// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.otel;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.client.dsl.RequestInstrumentation;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import org.junit.jupiter.api.Test;

/** OliviaDB/oliviadb#111: a client span per request, current while it is sent, a child of the caller's span. */
class OtelRequestInstrumentationTest {
    @Test
    void aSpanPerRequestIsCurrentWhileSentAndEndsWithItsOutcome() {
        InMemorySpanExporter exporter = InMemorySpanExporter.create();
        OpenTelemetrySdk otel = OpenTelemetrySdk.builder()
                .setTracerProvider(SdkTracerProvider.builder()
                        .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                        .build())
                .build();
        var instrumentation = new OtelRequestInstrumentation(otel);
        Span parent = otel.getTracer("test").spanBuilder("caller").startSpan();
        try (var ignored = parent.makeCurrent()) {
            var ok = instrumentation.start("read");
            String sent;
            try (RequestInstrumentation.Scope s = ok.makeCurrent()) {
                sent = OtelTraceparent.current().get();
            }
            ok.end("ok", null);
            var failed = instrumentation.start("txn");
            failed.end("412", new IllegalStateException("precondition"));
            assertNotNull(sent);
            var spans = exporter.getFinishedSpanItems();
            assertEquals(2, spans.size());
            SpanData read = spans.get(0);
            assertEquals("oliviadb read", read.getName());
            assertEquals(SpanKind.CLIENT, read.getKind());
            assertEquals(parent.getSpanContext().getSpanId(), read.getParentSpanId());
            // what the server is told is this request's span, a child of the caller's
            // (the flags are the span's own: sampled is bit 0; newer SDKs also set bit 1, "random
            // trace id", of W3C Trace Context level 2)
            assertTrue(read.getSpanContext().getTraceFlags().isSampled());
            assertEquals(
                    "00-" + read.getTraceId() + "-" + read.getSpanId() + "-"
                            + read.getSpanContext().getTraceFlags().asHex(),
                    sent);
            assertEquals(StatusCode.UNSET, read.getStatus().getStatusCode());
            SpanData txn = spans.get(1);
            assertEquals(StatusCode.ERROR, txn.getStatus().getStatusCode());
            assertEquals(
                    "412",
                    txn.getAttributes().get(io.opentelemetry.api.common.AttributeKey.stringKey("oliviadb.outcome")));
            assertEquals(1, txn.getEvents().size(), "the exception is recorded");
        } finally {
            parent.end();
        }
    }
}
