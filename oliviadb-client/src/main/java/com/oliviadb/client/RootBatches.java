// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Sending a batch of operations as transactions. The default profile's {@code txn scope aggregate}
 * refuses a transaction that writes two aggregate records (403, nothing applied; OliviaDB/oliviadb#269):
 * {@link #send} then sends the batch again as one transaction for each run of operations on the same
 * root (the first two levels of the path, {@code Customer/C1}), in the order given, and sets
 * {@code byRoot} so that later batches are cut that way at once. A transaction the server refuses with 413
 * {@code txn-too-large} (above the profile's bound, nothing applied) is sent again in halves, down to one
 * operation, which then fails.
 */
public final class RootBatches {
    private RootBatches() {}

    /** Sends the operations {@code start} to {@code end}. */
    @FunctionalInterface
    public interface Sender {
        /** Sends operations in range {@code [start, end)} as one transaction. */
        void send(int start, int end);
    }

    /**
     * What became of the operations {@code start} to {@code end}: sent as one transaction ({@code error} null
     * when it was applied), or not sent ({@code sent} false) because an earlier transaction failed.
     */
    public record Result(int start, int end, boolean sent, RuntimeException error) {}

    /** The aggregate record a path belongs to: its first two levels. */
    static String rootOf(String path) {
        String p = path.startsWith("/") ? path.substring(1) : path;
        String[] parts = p.split("/", 3);
        return parts.length < 2 ? p : parts[0] + "/" + parts[1];
    }

    /**
     * The ranges {@code [start, end)} of {@code paths} that go into one transaction: runs of at most
     * {@code size} consecutive operations on the same aggregate record. The order is kept.
     */
    public static List<int[]> rootRuns(List<String> paths, int size) {
        List<int[]> out = new ArrayList<>();
        int start = 0;
        for (int i = 1; i <= paths.size(); i++) {
            if (i == paths.size() || i - start >= size || !rootOf(paths.get(i)).equals(rootOf(paths.get(start)))) {
                out.add(new int[] {start, i});
                start = i;
            }
        }
        return paths.isEmpty() ? List.of() : out;
    }

    /**
     * Sends the operations {@code a} to {@code b} ({@code paths} has the path of every operation) with
     * {@code sender}, as one transaction; when the server refuses it with 403 and it spans several
     * roots, as one transaction for each run of the same root. Gives the result of every transaction, in
     * order; after a failure the rest is not sent when {@code stopAtFailure}.
     */
    public static List<Result> send(
            List<String> paths, int a, int b, Sender sender, AtomicBoolean byRoot, boolean stopAtFailure) {
        List<Result> out = new ArrayList<>();
        List<int[]> todo = new ArrayList<>();
        for (int[] r : byRoot.get() ? rootRuns(paths.subList(a, b), b - a) : List.of(new int[] {0, b - a})) {
            todo.add(new int[] {a + r[0], a + r[1]});
        }
        boolean failed = false;
        while (!todo.isEmpty()) {
            int[] r = todo.remove(0);
            if (failed && stopAtFailure) {
                out.add(new Result(r[0], r[1], false, null));
                continue;
            }
            try {
                sender.send(r[0], r[1]);
                out.add(new Result(r[0], r[1], true, null));
            } catch (OliviaDbException.ForbiddenException e) {
                List<int[]> parts = rootRuns(paths.subList(r[0], r[1]), r[1] - r[0]);
                if (parts.size() > 1) {
                    byRoot.set(true);
                    List<int[]> again = new ArrayList<>();
                    for (int[] p : parts) {
                        again.add(new int[] {r[0] + p[0], r[0] + p[1]});
                    }
                    todo.addAll(0, again);
                    continue;
                }
                out.add(new Result(r[0], r[1], true, e));
                failed = true;
            } catch (RuntimeException e) {
                // A transaction above the profile's bound (413 txn-too-large; OliviaDB/oliviadb#269) or a
                // request above the server's size limit (413 body-too-large; #1122) applied nothing and
                // is sent again in halves, down to one operation.
                if (r[1] - r[0] > 1
                        && e instanceof OliviaDbException x
                        && x.status() == 413
                        && (x.type().endsWith("txn-too-large") || x.type().endsWith("body-too-large"))) {
                    int mid = r[0] + (r[1] - r[0] + 1) / 2;
                    todo.add(0, new int[] {mid, r[1]});
                    todo.add(0, new int[] {r[0], mid});
                    continue;
                }
                out.add(new Result(r[0], r[1], true, e));
                failed = true;
            }
        }
        return out;
    }
}
