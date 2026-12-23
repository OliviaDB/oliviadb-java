// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.dli;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** A search argument the code page cannot hold is refused: replaced, it would find another key (OliviaDB/oliviadb#938). */
class SsaTextTest {
    @Test
    void refusesAQualificationValueOutsideTheCodePage() {
        for (Runtime rt : Runtime.values()) {
            SsaList ssas = SsaList.of("CUST").qualify("CUSTNO", SsaList.Op.EQ, "Ω00001");
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> ssas.bytes(rt));
            assertTrue(
                    e.getMessage().contains("CUSTNO")
                            && e.getMessage().contains("U+03A9 is not in code page " + rt.charset.name()),
                    e.getMessage());
        }
    }
}
