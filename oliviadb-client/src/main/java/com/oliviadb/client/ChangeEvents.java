// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * The change stream of {@code GET /v1/changes} as server-sent events, opened by {@link
 * OliviaDbClient#changeStream}: iterate it for the records (a {@link WatchEvent}, the id the
 * position). {@link #startPosition()} is the position the stream starts after, as the server fixed
 * it (the {@code started} event, spec native-protocol.md 4); empty when the server did not say. A stream the
 * server ends with an {@code error} event (it shuts down, or the credential no longer authenticates) makes
 * {@link #hasNext()} throw that problem as an {@link OliviaDbException}; open the stream again after the last
 * position when it is retryable.
 *
 * <p>A change stream never ends by itself. A connection that is lost or closed by anything but {@link #close} makes
 * {@link #hasNext()} throw a retryable {@link OliviaDbException.UnavailableException}: open the stream again after the
 * last position. {@link #hasNext()} returns {@code false} only after {@link #close}, or after the problem has been
 * thrown.
 *
 * {@snippet :
 * import com.oliviadb.client.ChangeEvents;
 * import com.oliviadb.client.OliviaDbClient;
 * import com.oliviadb.client.WatchEvent;
 * import java.net.URI;
 * import java.util.List;
 * try (OliviaDbClient client = OliviaDbClient.builder(URI.create("https://localhost:8443"))
 *                 .apiKey("dev-key")
 *                 .build();
 *         ChangeEvents stream = client.changeStream(List.of("Shelf/*"), "now")) {
 *     System.out.println(stream.startPosition() + " " + stream.startConfirmed());
 *     if (stream.hasNext()) {
 *         WatchEvent ev = stream.next();
 *         System.out.println(ev.id() + " " + ev.data());
 *     }
 * }
 * }
 */
public final class ChangeEvents implements Iterator<WatchEvent>, AutoCloseable {
    private record Item(String id, String event, String data) {}

    private static final Item END = new Item("", "", "");

    private final BlockingQueue<Item> queue = new LinkedBlockingQueue<>();
    private final Stream<String> lines;
    private final Function<String, JsonNode> parse;
    private String start;
    private Item held;
    private WatchEvent next;
    private boolean ended;

    ChangeEvents(Stream<String> lines, Duration wait, Function<String, JsonNode> parse) {
        this.lines = lines;
        this.parse = parse;
        Thread reader = new Thread(this::read, "oliviadb-sse");
        reader.setDaemon(true);
        reader.start();
        try {
            Item first = queue.poll(wait.toMillis(), TimeUnit.MILLISECONDS);
            if (first == END) {
                ended = true;
            } else if (first != null && "started".equals(first.event())) {
                start = parse.apply(first.data()).path("position").asText("");
            } else {
                held = first;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private volatile boolean closed;

    private void read() {
        String id = "";
        String event = "message";
        List<String> data = new ArrayList<>();
        try {
            for (Iterator<String> it = lines.iterator(); it.hasNext(); ) {
                String line = it.next();
                if (line.isEmpty()) {
                    if (!data.isEmpty()) {
                        queue.add(new Item(id, event, String.join("\n", data)));
                    }
                    id = "";
                    event = "message";
                    data.clear();
                } else if (line.startsWith("id:")) {
                    id = line.substring(3).trim();
                } else if (line.startsWith("event:")) {
                    event = line.substring(6).trim();
                } else if (line.startsWith("data:")) {
                    data.add(line.substring(5).trim());
                }
            }
        } catch (RuntimeException e) {
            // A dropped connection: the same as one that ended, below.
        }
        if (!closed) {
            // The stream never ends by itself: open it again from the last position (OliviaDB/oliviadb#1167).
            queue.add(new Item(
                    "",
                    "error",
                    "{\"type\":\"unavailable\",\"status\":503,\"retryable\":true,"
                            + "\"detail\":\"the change stream was dropped: open it again from the last position\"}"));
        }
        queue.add(END);
    }

    /** The position the stream starts after, as the server fixed it; empty when it did not say. */
    public Optional<String> startPosition() {
        return Optional.ofNullable(start);
    }

    /** Whether the server acknowledged the start ({@link #startPosition()} is present). */
    public boolean startConfirmed() {
        return start != null;
    }

    @Override
    public boolean hasNext() {
        if (next != null) {
            return true;
        }
        while (!ended) {
            Item it;
            if (held != null) {
                it = held;
                held = null;
            } else {
                try {
                    it = queue.take();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }
            if (it == END) {
                ended = true;
            } else if ("error".equals(it.event())) {
                // The server ends the stream with its problem (a drain at SIGTERM, a lost credential).
                ended = true;
                JsonNode problem = parse.apply(it.data());
                throw OliviaDbException.of(problem.path("status").asInt(503), problem);
            } else if (!"started".equals(it.event())) {
                next = new WatchEvent(it.id(), parse.apply(it.data()));
                return true;
            }
        }
        return false;
    }

    @Override
    public WatchEvent next() {
        if (!hasNext()) {
            throw new NoSuchElementException();
        }
        WatchEvent e = next;
        next = null;
        return e;
    }

    /** Ends the stream. */
    @Override
    public void close() {
        closed = true;
        lines.close();
    }
}
