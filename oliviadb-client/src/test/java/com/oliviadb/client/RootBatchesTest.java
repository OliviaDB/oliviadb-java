// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/**
 * OliviaDB/oliviadb#269: a transaction above {@code txn scope ... max N records} is refused (413
 * {@code txn-too-large}, nothing applied): it is sent again in halves, a single operation that is still too
 * large fails, and a plain 413 (a body limit) is not halved.
 */
class RootBatchesTest {
    private static OliviaDbException problem(String type) {
        try {
            return OliviaDbException.of(
                    413, new ObjectMapper().readTree("{\"type\":\"" + type + "\",\"detail\":\"x\"}"));
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void aTransactionAboveTheBoundIsHalved() {
        List<String> paths = Collections.nCopies(10, "R/a");
        List<Integer> sent = new ArrayList<>();
        List<RootBatches.Result> out = RootBatches.send(
                paths,
                0,
                10,
                (s, e) -> {
                    sent.add(e - s);
                    if (e - s > 3) {
                        throw problem("https://olivia-db.com/problems/txn-too-large");
                    }
                },
                new AtomicBoolean(),
                true);
        assertEquals(List.of(10, 5, 3, 2, 5, 3, 2), sent);
        assertTrue(out.stream().allMatch(r -> r.sent() && r.error() == null));
        assertEquals(10, out.stream().mapToInt(r -> r.end() - r.start()).sum());
    }

    @Test
    void oneOperationThatIsTooLargeFailsAndAPlain413IsNotHalved() {
        OliviaDbException tooLarge = problem("txn-too-large");
        List<RootBatches.Result> one = RootBatches.send(
                Collections.nCopies(3, "R/a"),
                0,
                1,
                (s, e) -> {
                    throw tooLarge;
                },
                new AtomicBoolean(),
                true);
        assertEquals(1, one.size());
        assertSame(tooLarge, one.get(0).error());
        List<Integer> sent = new ArrayList<>();
        OliviaDbException plain = problem("payload-too-large");
        List<RootBatches.Result> two = RootBatches.send(
                Collections.nCopies(4, "R/a"),
                0,
                4,
                (s, e) -> {
                    sent.add(e - s);
                    throw plain;
                },
                new AtomicBoolean(),
                true);
        assertEquals(List.of(4), sent);
        assertSame(plain, two.get(0).error());
    }
}
