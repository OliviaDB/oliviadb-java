// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.OliviaDbException;
import com.oliviadb.client.dsl.CanGet;
import com.oliviadb.client.dsl.Db;
import com.oliviadb.client.dsl.ModelType;
import com.oliviadb.client.dsl.NodePath;
import com.oliviadb.client.dsl.Path;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * OliviaDB/oliviadb#249: a read inside a transaction of a node the transaction has written is refused
 * (the operations are sent at the commit, so the read would answer "not found"), and the template
 * outside a transaction raises Spring's data access exceptions, not the client's. The expected
 * exception types are those of Spring Framework's "Consistent Exception Hierarchy"
 * (DataRetrievalFailureException for a missing row).
 */
class AggregateTemplateReadsTest {
    private final Db db = Mockito.spy(new Db(Mockito.mock(OliviaDbClient.class)));
    private final AggregateTransactionManager manager = new AggregateTransactionManager(db);
    private final AggregateTemplate<Db> template = new AggregateTemplate<>(db);

    static final class Node implements NodePath<Object>, CanGet {
        private final String text;

        Node(String text) {
            this.text = text;
        }

        @Override
        public Path path() {
            return Path.of(text);
        }

        @Override
        public ModelType<Object> type() {
            return null;
        }
    }

    private static OliviaDbException notFound() throws Exception {
        JsonNode body = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree("{\"type\":\"not-found\",\"detail\":\"Shelf/s1: not found\"}");
        return OliviaDbException.of(404, body);
    }

    @Test
    void aReadOfAWrittenNodeInTheSameTransactionIsRefused() {
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            AggregateTransactionManager.noteWrite(db, "Shelf/s1");
            for (String read : new String[] {"Shelf/s1", "Shelf/s1/Book/9", "Shelf"}) {
                var e = assertThrows(IllegalStateException.class, () -> template.find(new Node(read)), read);
                assertTrue(e.getMessage().contains("after a write of Shelf/s1"), e.getMessage());
            }
            // Another node is not the written one.
            assertEquals(null, AggregateTransactionManager.overlapsWrite(db, "Shelf/s2"));
            assertEquals(null, AggregateTransactionManager.overlapsWrite(db, "Shelf/s10"));
        });
    }

    @Test
    void aMissingNodeOutsideATransactionIsASpringException() throws Exception {
        Mockito.doThrow(notFound()).when(db).get(Mockito.any(Node.class));
        assertThrows(DataRetrievalFailureException.class, () -> template.get(new Node("Shelf/s1")));
        assertFalse(template.find(new Node("Shelf/s1")).isPresent());
    }
}
