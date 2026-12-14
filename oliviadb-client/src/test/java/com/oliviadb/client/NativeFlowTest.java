// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static com.oliviadb.client.NativeExchangeTest.cancel;
import static com.oliviadb.client.NativeExchangeTest.request;
import static com.oliviadb.client.NativeFailuresTest.frame;
import static com.oliviadb.client.NativeFailuresTest.status;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class NativeFlowTest {
    private static final class Collect<T> implements Flow.Subscriber<T> {
        final LinkedBlockingQueue<T> seen = new LinkedBlockingQueue<>();
        final CompletableFuture<Void> end = new CompletableFuture<>();
        Flow.Subscription sub;

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            sub = subscription;
        }

        @Override
        public void onNext(T item) {
            seen.add(item);
        }

        @Override
        public void onError(Throwable failure) {
            end.completeExceptionally(failure);
        }

        @Override
        public void onComplete() {
            end.complete(null);
        }
    }

    @Test
    void endWaitsForDemandForBufferedItems() throws Exception {
        try (var peer = new NativeExchangeTest.Peer((in, out) -> {
                    int watch = request(in);
                    out.write(frame(0x15, watch, new byte[0]));
                    out.write(frame(0x15, watch, new byte[0]));
                    out.write(frame(0x16, watch, new byte[0]));
                });
                var client = peer.connect()) {
            var next = new AtomicInteger();
            var sub = new Collect<Integer>();
            client.changesPublisher(List.of("Shelf/*"), "start", 2, change -> next.incrementAndGet())
                    .subscribe(sub);
            sub.sub.request(1);
            assertEquals(1, sub.seen.poll(5, TimeUnit.SECONDS));
            peer.finished.get(5, TimeUnit.SECONDS);
            assertEquals(1, next.get());
            assertFalse(sub.end.isDone());
            sub.sub.request(1);
            sub.end.get(5, TimeUnit.SECONDS);
            assertEquals(List.of(2), List.copyOf(sub.seen));
        }
    }

    @Test
    void aFullBufferCancelsOnlyTheWatchAndDoesNotBlockOtherRequests() throws Exception {
        var registered = new CompletableFuture<Void>();
        try (var peer = new NativeExchangeTest.Peer((in, out) -> {
                    int watch = request(in);
                    out.write(frame(0x15, watch, new byte[0]));
                    out.write(frame(0x15, watch, new byte[0]));
                    cancel(in, watch);
                    registered.complete(null);
                    int query = request(in);
                    out.write(frame(0x13, query, status(200, "ok", "still connected")));
                });
                var client = peer.connect()) {
            var sub = new Collect<NativeClient.Change>();
            client.changesPublisher(List.of("Shelf/*"), "start", 1, change -> change)
                    .subscribe(sub);
            var failure = assertThrows(ExecutionException.class, () -> sub.end.get(5, TimeUnit.SECONDS));
            assertInstanceOf(OliviaDbException.UnavailableException.class, failure.getCause());
            assertTrue(failure.getCause().getMessage().contains("change buffer full"));
            assertTrue(sub.seen.isEmpty(), "no demand");
            registered.get(5, TimeUnit.SECONDS);
            assertEquals(200, client.txnAsync(null).get(5, TimeUnit.SECONDS).status);
            peer.finished.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void cancelAndInvalidDemandStopTheWatch() throws Exception {
        for (boolean invalid : new boolean[] {false, true}) {
            var sent = new CompletableFuture<Void>();
            try (var peer = new NativeExchangeTest.Peer((in, out) -> {
                        int stream = request(in);
                        sent.complete(null);
                        cancel(in, stream);
                    });
                    var client = peer.connect()) {
                var sub = new Collect<NativeClient.Change>();
                client.changesPublisher(List.of("Shelf/*"), "start").subscribe(sub);
                sent.get(5, TimeUnit.SECONDS);
                if (invalid) {
                    sub.sub.request(0);
                    var failure = assertThrows(ExecutionException.class, () -> sub.end.get(5, TimeUnit.SECONDS));
                    assertInstanceOf(IllegalArgumentException.class, failure.getCause());
                } else {
                    sub.sub.cancel();
                }
                peer.finished.get(5, TimeUnit.SECONDS);
                assertTrue(sub.seen.isEmpty());
                assertEquals(invalid, sub.end.isDone(), "cancellation does not signal a terminal event");
            }
        }
    }

    @Test
    void closingTheConnectionDeliversTypedUnavailableWithoutDemand() throws Exception {
        try (var peer = new NativeExchangeTest.Peer((in, out) -> request(in));
                var client = peer.connect()) {
            var sub = new Collect<NativeClient.Change>();
            client.changesPublisher(List.of("Shelf/*"), "now").subscribe(sub);
            var failure = assertThrows(ExecutionException.class, () -> sub.end.get(5, TimeUnit.SECONDS));
            assertInstanceOf(OliviaDbException.UnavailableException.class, failure.getCause());
        }
    }
}
