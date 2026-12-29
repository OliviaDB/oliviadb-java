// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * {@code BigDecimal}, which a decimal field is, against the arithmetic cases of the specification:
 * {@code conformance/decimal-arithmetic.json}, kept here as a copy with its hash pinned.
 */
class DecimalArithmeticTest {
    // SHA-256 of conformance/decimal-arithmetic.json in oliviadb-spec.
    private static final String SHA256 = "6a6a0c12e904809486f0f45fb2e3fb45c09e24a9677369a112a1aa6b02d2d292";
    private static final Map<String, RoundingMode> ROUNDING = Map.of(
            "exact", RoundingMode.UNNECESSARY,
            "down", RoundingMode.DOWN,
            "up", RoundingMode.UP,
            "floor", RoundingMode.FLOOR,
            "ceiling", RoundingMode.CEILING,
            "half-up", RoundingMode.HALF_UP,
            "half-even", RoundingMode.HALF_EVEN);

    private static JsonNode cases() throws IOException, NoSuchAlgorithmException {
        try (var in = DecimalArithmeticTest.class.getResourceAsStream("/conformance/decimal-arithmetic.json")) {
            byte[] raw = in.readAllBytes();
            assertEquals(
                    SHA256,
                    HexFormat.of()
                            .formatHex(MessageDigest.getInstance("SHA-256").digest(raw)));
            return new ObjectMapper().readTree(raw);
        }
    }

    @Test
    void multiply() throws Exception {
        for (JsonNode c : cases().get("multiply")) {
            var product = new BigDecimal(c.get("a").asText())
                    .multiply(new BigDecimal(c.get("b").asText()));
            assertEquals(c.get("product").asText(), product.toPlainString(), c.toString());
        }
    }

    @Test
    void round() throws Exception {
        for (JsonNode c : cases().get("round")) {
            var value = new BigDecimal(c.get("value").asText());
            int scale = c.get("scale").asInt();
            var mode = ROUNDING.get(c.get("mode").asText());
            if (c.has("error")) {
                assertThrows(ArithmeticException.class, () -> value.setScale(scale, mode), c.toString());
            } else {
                assertEquals(
                        c.get("result").asText(), value.setScale(scale, mode).toPlainString(), c.toString());
            }
        }
    }
}
