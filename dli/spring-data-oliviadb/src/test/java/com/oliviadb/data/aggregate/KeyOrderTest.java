// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Comparator;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * OliviaDB/oliviadb#254: the range of {@code findByIdBetween} is compared in the server's key
 * order, the UTF-8 bytes of the key, which is the order of code points. {@code String.compareTo}
 * orders by UTF-16 units, so U+1F600 (the surrogates D83D DE00) sorts before U+E000 there. The
 * order of the bytes: RFC 3629 (UTF-8 encodes code points in an order-preserving way up to U+10FFFF).
 */
class KeyOrderTest {
    private static final String PRIVATE_USE = "P";
    private static final String FULLWIDTH = "PＡ";
    private static final String EMOJI = "P" + new String(Character.toChars(0x1F600));

    @Test
    void naturalOrderGivenForAStringKeyIsTheServersOrder() {
        // What generated code written before the fix passes.
        var order = AggregateRepositoryContractTest.mapping().withKeyRanges(Comparator.naturalOrder()).keyOrder;
        assertThat(order.compare(PRIVATE_USE, EMOJI)).isNegative();
        assertThat(order.compare(EMOJI, PRIVATE_USE)).isPositive();
        assertThat(order.compare(FULLWIDTH, EMOJI)).isNegative();
        assertThat(order.compare(PRIVATE_USE, PRIVATE_USE)).isZero();
        assertThat(order.compare("P", "P" + "A")).isNegative();
    }

    @Test
    void theServersOrderSortsAsTheUtf8BytesDo() {
        var keys = List.of(EMOJI, FULLWIDTH, "Pz", PRIVATE_USE, "PA", "P");
        var byBytes = keys.stream()
                .sorted(Comparator.comparing(k -> new String(
                        k.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        java.nio.charset.StandardCharsets.ISO_8859_1)))
                .toList();
        var byOrder = keys.stream().sorted(AggregateMapping.<String>utf8Order()).toList();
        assertThat(byOrder).isEqualTo(byBytes);
        assertThat(byOrder).containsExactly("P", "PA", "Pz", PRIVATE_USE, FULLWIDTH, EMOJI);
    }
}
