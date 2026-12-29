// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.embedded;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.oliviadb.client.model.EntityDb;
import com.oliviadb.client.model.Ref;
import com.oliviadb.client.schema.Aggregate;
import com.oliviadb.client.schema.Child;
import com.oliviadb.client.schema.Field;
import com.oliviadb.client.schema.Key;
import com.oliviadb.client.schema.Profile;
import com.oliviadb.client.schema.SchemaEmitter;
import org.junit.jupiter.api.Test;

/** The model on an embedded database: children that share a key are each read, changed and deleted. */
class EmbeddedTwinsTest {
    @Aggregate
    @Profile(
            name = "app",
            service = "svc",
            settings = {"consistency strong", "txn scope cross"},
            grants = {
                "get Till/{id}/**",
                "insert Till",
                "insert Till/{id}/Sale",
                "update Till/{id}/Sale/{number}",
                "delete Till/{id}/Sale/{number}"
            })
    static class Till {
        @Key(type = "string(8)")
        String id;

        Till() {}

        Till(String id) {
            this.id = id;
        }
    }

    @Child(parent = Till.class)
    static class Sale {
        @Key(type = "string(8)")
        String number;

        @Field(number = 1, type = "string(16)")
        String note;

        Sale() {}

        Sale(String number, String note) {
            this.number = number;
            this.note = note;
        }
    }

    @Test
    void twoChildrenWithOneKey() {
        if (!"1".equals(System.getenv("OLIVIADB_REQUIRE_EMBEDDED"))) {
            assumeTrue(Embedded.available(), "the embedded library is not found (OLIVIADB_EMBEDDED_LIB)");
        }
        try (Embedded store = Embedded.open(SchemaEmitter.emit("tills", 1, Till.class, Sale.class))) {
            EntityDb db = EntityDb.open(store.freshTenant("svc"), "tills", 1, Till.class, Sale.class);
            db.insert(new Till("t1"));
            var till = db.ref(Till.class, "t1");
            var a = new Sale("s-1", "a");
            var first = db.insertUnder(till, a);
            var second = db.insertUnder(till, new Sale("s-1", "b"));
            assertNotEquals(first.address(), second.address());
            a.note = "a2";
            db.save(a);
            var sales = db.repository(Sale.class);
            var b = Ref.of(sales.list(till).stream().toList().get(1));
            assertEquals("b", sales.get(b).note);
            db.delete(sales.get(b));
            assertEquals("a2", sales.list(till).stream().toList().get(0).note);
            db.delete(first.address());
            assertEquals(0, sales.list(till).stream().count());
        }
    }
}
