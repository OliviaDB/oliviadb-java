// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.dsl.CanGet;
import com.oliviadb.client.dsl.CanInsert;
import com.oliviadb.client.dsl.CanList;
import com.oliviadb.client.dsl.CollPath;
import com.oliviadb.client.dsl.Db;
import com.oliviadb.client.dsl.FieldType;
import com.oliviadb.client.dsl.ModelType;
import com.oliviadb.client.dsl.NodePath;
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

    public record Account(String id, String taxId, String name) {
        static final ModelType<Account> TYPE = ModelType.<Account>of(
                        "Account", "sha256:f4ed0c00aa38967bf3950edf7f24f8a2c90bee02b76dafe62818192b4c09425c")
                .key("id", FieldType.string(16))
                .masked(1, "tax_id", FieldType.string(11), false)
                .field(2, "name", FieldType.string(40))
                .build(row -> new Account(row.str("id"), row.str("taxId"), row.str("name")));

        static AccountNode key(String id) {
            return new AccountNode(Path.root("Account").level(Path.levelOf(id)));
        }
    }

    record AccountNode(Path path) implements NodePath<Account>, CanGet {
        @Override
        public ModelType<Account> type() {
            return Account.TYPE;
        }
    }

    record AccountColl() implements CollPath<Account, Account>, CanList {
        @Override
        public Path path() {
            return Path.root("Account");
        }

        @Override
        public ModelType<Account> type() {
            return Account.TYPE;
        }
    }

    @Test
    void aMaskedFieldIsNamedWithTheWayOut() {
        var account = new Account("a1", "*******6789", "a");
        try (OliviaDbClient client = OliviaDbClient.builder(URI.create("http://127.0.0.1:9"))
                .apiKey("x")
                .build()) {
            Db db = new Db(client);
            var repository = new SimpleAggregateRepository<>(
                    AggregateMapping.readOnly(
                            Account.class, String.class, "id", Account::id, Account::key, new AccountColl()),
                    new AggregateTemplate<>(db),
                    new AggregateTransactionManager(db));
            assertThatThrownBy(() -> repository.save(account))
                    .isInstanceOf(UnsupportedOperationException.class)
                    .hasMessageContaining("the profile shows taxId only masked")
                    .hasMessageContaining("AggregateTemplate.update(path, patch)");
            assertThatThrownBy(() -> repository.deleteById("a1"))
                    .isInstanceOf(UnsupportedOperationException.class)
                    .hasMessageContaining("only masked")
                    .hasMessageContaining("delete grant");
        }
    }
}
