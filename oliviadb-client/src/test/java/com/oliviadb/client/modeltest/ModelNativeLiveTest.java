// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.oliviadb.client.NativeClient;
import com.oliviadb.client.NativePool;
import com.oliviadb.client.model.EntityDb;
import com.oliviadb.client.schema.Aggregate;
import com.oliviadb.client.schema.Field;
import com.oliviadb.client.schema.Key;
import com.oliviadb.client.schema.SchemaException;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/** Every test of {@link ModelLiveTest} over the native protocol (the lost answers stay on HTTP). */
class ModelNativeLiveTest extends ModelLiveTest {
    private NativePool pool;

    @Override
    EntityDb open() {
        Assumptions.assumeTrue(server.ca != null, "OLIVIADB_TEST_DIR has no certificate for the native protocol");
        pool = NativePool.tls(
                List.of(server.nativeHost + ":" + server.nativePort),
                new NativeClient.TlsOptions().caFile(server.ca),
                "token",
                ModelServer.KEY,
                4);
        return EntityDb.open(pool, "bank", 1, Bank.CLASSES);
    }

    @AfterAll
    void closePool() {
        if (pool != null) {
            pool.close();
        }
    }

    /** A class that does not fit: over native it is found at its first decoded node. */
    @Aggregate(name = "Person")
    record Wrong(@Key String id, @Field(number = 1) int email) {}

    @Test
    void aClassThatDoesNotFitFailsBeforeAnObjectIsBuilt() {
        db.insert(Person.of("wrong-class", "Kyiv", 1));
        EntityDb other = EntityDb.open(pool, "bank", 1, Wrong.class);
        assertThrows(
                SchemaException.class, () -> other.repository(Wrong.class).get(other.ref(Wrong.class, "wrong-class")));
        assertEquals(
                "Kyiv",
                db.repository(Person.class)
                        .get(db.ref(Person.class, "wrong-class"))
                        .city());
    }
}
