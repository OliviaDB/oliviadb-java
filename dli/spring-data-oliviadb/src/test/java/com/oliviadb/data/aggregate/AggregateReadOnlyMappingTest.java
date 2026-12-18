// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.dsl.CanInsert;
import com.oliviadb.client.dsl.CanList;
import com.oliviadb.client.dsl.CollPath;
import com.oliviadb.client.dsl.Db;
import com.oliviadb.client.dsl.ModelType;
import com.oliviadb.client.dsl.Path;
import com.oliviadb.data.aggregate.AggregateRepositoryContractTest.NewShelf;
import com.oliviadb.data.aggregate.AggregateRepositoryContractTest.Shelf;
import com.oliviadb.spring.client.AggregateTemplate;
import com.oliviadb.spring.client.AggregateTransactionManager;
import java.net.URI;
import org.junit.jupiter.api.Test;

/**
 * A profile that grants less than get, list, insert, update and delete still binds a repository
 * (OliviaDB/oliviadb#253, #327): the writes it lacks are refused where they are called, naming
 * the grant, before anything is sent (the client points at a closed port, so a request would
 * fail differently).
 */
class AggregateReadOnlyMappingTest {
    record ReadColl() implements CollPath<Shelf, NewShelf>, CanList {
        @Override
        public Path path() {
            return Path.root("Shelf");
        }

        @Override
        public ModelType<Shelf> type() {
            return Shelf.TYPE;
        }
    }

    record AppendColl() implements CollPath<Shelf, NewShelf>, CanList, CanInsert {
        @Override
        public Path path() {
            return Path.root("Shelf");
        }

        @Override
        public ModelType<Shelf> type() {
            return Shelf.TYPE;
        }
    }

    private static <R> R with(
            java.util.function.Function<SimpleAggregateRepository<Shelf, String>, R> f, boolean append) {
        try (OliviaDbClient client = OliviaDbClient.builder(URI.create("http://127.0.0.1:9"))
                .apiKey("x")
                .build()) {
            Db db = new Db(client);
            AggregateMapping<Shelf, String> mapping = append
                    ? AggregateMapping.appendOnly(
                            Shelf.class,
                            String.class,
                            "id",
                            Shelf::id,
                            Shelf::key,
                            new AppendColl(),
                            r -> new NewShelf(r.id(), r.label(), r.count()))
                    : AggregateMapping.readOnly(Shelf.class, String.class, "id", Shelf::id, Shelf::key, new ReadColl());
            return f.apply(new SimpleAggregateRepository<>(
                    mapping, new AggregateTemplate<>(db), new AggregateTransactionManager(db)));
        }
    }

    @Test
    void aReadOnlyMappingRefusesEveryWriteByName() {
        var shelf = new Shelf("s1", "a", 1, null);
        assertThatThrownBy(() -> with(r -> r.save(shelf), false))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("insert and update grants");
        assertThatThrownBy(() -> with(
                        r -> {
                            r.deleteById("s1");
                            return null;
                        },
                        false))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("delete grant");
    }

    @Test
    void anAppendOnlyMappingInsertsAndRefusesUpdateAndDelete() {
        var shelf = new Shelf("s1", "a", 1, null);
        // A save of a new entity goes to the insert (the closed port answers, not the mapping).
        assertThatThrownBy(() -> with(r -> r.save(shelf), true)).isNotInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> with(r -> r.upsert(shelf), true))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("update grant");
        assertThatThrownBy(() -> with(
                        r -> {
                            r.deleteById("s1");
                            return null;
                        },
                        true))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("delete grant");
    }
}
