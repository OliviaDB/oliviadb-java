// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.oliviadb.client.dsl.Path;
import org.junit.jupiter.api.Test;

/** A key part that is empty is not sent: {@code Product/} is the listing of all products. */
class RefusedBeforeSendingTest {
    @Test
    void anEmptyKeyPartIsRefused() {
        var refused = assertThrows(
                OliviaDbException.InvalidRequestException.class,
                () -> Path.root("Product").key(""));
        assertEquals(400, refused.status());
        assertEquals("Product/p", Path.root("Product").key("p").toString());
    }
}
