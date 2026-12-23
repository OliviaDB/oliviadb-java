// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Percent escapes that are not UTF-8 are refused: replaced, they would be another key (OliviaDB/oliviadb#572). */
class RefUtf8Test {
    @Test
    void escapesThatAreNotUtf8AreRefused() {
        for (String t : new String[] {"C1/%E2%28", "C1/%C3", "bad%zz"}) {
            assertThrows(DecodeException.class, () -> new Ref<>(t).keyParts(), t);
            assertThrows(DecodeException.class, () -> new com.oliviadb.client.v2.Ref<>(t).key(), t);
        }
        assertEquals(List.of("M 1", "x", "é", "c+1", "ü"), new Ref<>("M%201,x/%C3%A9/c+1,ü").keyParts());
    }
}
