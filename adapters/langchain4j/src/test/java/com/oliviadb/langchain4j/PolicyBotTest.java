// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.langchain4j;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "OLIVIADB_SERVER_URL", matches = ".+")
class PolicyBotTest {
    @Test
    void retrievesAndRemembersAcrossProcesses() {
        List<String> root = List.of("lc4j-ex", UUID.randomUUID().toString());
        PolicyBot b = new PolicyBot(OliviaDbChatMemoryStoreTest.oliviadb(), root);
        b.load();
        assertEquals(
                "Refunds are paid within 30 days of the return. (1 messages so far)",
                b.ask("u1", "When do I get my money back after returning an item?"));
        PolicyBot b2 = new PolicyBot(OliviaDbChatMemoryStoreTest.oliviadb(), root);
        assertEquals(
                "Shipping to Bulgaria takes five working days. (3 messages so far)",
                b2.ask("u1", "How long does delivery to Bulgaria take?"));
    }
}
