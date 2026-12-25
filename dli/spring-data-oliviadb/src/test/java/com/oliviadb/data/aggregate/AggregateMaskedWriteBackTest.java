// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.dsl.CanDelete;
import com.oliviadb.client.dsl.CanGet;
import com.oliviadb.client.dsl.CanInsert;
import com.oliviadb.client.dsl.CanList;
import com.oliviadb.client.dsl.CanPut;
import com.oliviadb.client.dsl.CanUpdate;
import com.oliviadb.client.dsl.CollPath;
import com.oliviadb.client.dsl.Db;
import com.oliviadb.client.dsl.FieldType;
import com.oliviadb.client.dsl.ModelType;
import com.oliviadb.client.dsl.NodePath;
import com.oliviadb.client.dsl.Patch;
import com.oliviadb.client.dsl.Path;
import com.oliviadb.spring.client.AggregateTemplate;
import com.oliviadb.spring.client.AggregateTransactionManager;
import java.net.URI;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.InvalidDataAccessApiUsageException;

/**
 * A hand-written read-write mapping over a node with a masked field (tools/sdk.olv: {@code
 * Account.secret}): {@code upsert} of what was read is refused by the server, and the exception
 * says the field and the way out.
 */
@EnabledIfEnvironmentVariable(named = "OLIVIADB_SERVER_URL", matches = ".+")
class AggregateMaskedWriteBackTest {
    public record Account(String id, String label, String secret) {
        static final ModelType<Account> TYPE = ModelType.<Account>of(
                        "Account", "sha256:7263717f8438239438f9062616ccec7138649024f1882984d348f96a91df6d82")
                .key("id", FieldType.string(16))
                .field(1, "label", FieldType.string(40))
                .masked(2, "secret", FieldType.string(32), false)
                .build(row -> new Account(row.str("id"), row.str("label"), row.opt("secret", String.class)));

        static AccountNode key(String id) {
            return new AccountNode(Path.root("Account").level(Path.levelOf(id)));
        }
    }

    public record NewAccount(String id, String label, String secret) {}

    record AccountNode(Path path) implements NodePath<Account>, CanGet, CanUpdate<Patch>, CanDelete {
        @Override
        public ModelType<Account> type() {
            return Account.TYPE;
        }

        @Override
        public Patch patch() {
            return new Patch() {};
        }
    }

    record AccountColl() implements CollPath<Account, NewAccount>, CanList, CanInsert, CanPut {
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
    void whatWasReadIsNotWrittenBack() {
        var builder = OliviaDbClient.builder(URI.create(System.getenv("OLIVIADB_SERVER_URL")))
                .apiKey(System.getenv("OLIVIADB_API_KEY"));
        String ca = System.getenv("OLIVIADB_CA_FILE");
        if (ca != null && !ca.isEmpty()) {
            builder.caFile(java.nio.file.Path.of(ca));
        }
        try (OliviaDbClient client = builder.build()) {
            Db db = new Db(client);
            var repository = new SimpleAggregateRepository<>(
                    AggregateMapping.of(
                            Account.class,
                            String.class,
                            "id",
                            Account::id,
                            Account::key,
                            new AccountColl(),
                            a -> new NewAccount(a.id(), a.label(), a.secret())),
                    new AggregateTemplate<>(db),
                    new AggregateTransactionManager(db));
            String id = "s" + UUID.randomUUID().toString().substring(0, 8);
            repository.save(new Account(id, "one", "s3cret-123"));
            Account read = repository.findById(id).orElseThrow();
            assertThat(read.secret()).isNotEqualTo("s3cret-123");

            // An entity with no state signal is inserted by save, and the key is taken; upsert is
            // the call that would write it over the stored node.
            assertThatThrownBy(() -> repository.save(new Account(id, "two", read.secret())))
                    .isInstanceOf(DuplicateKeyException.class);
            assertThatThrownBy(() -> repository.upsert(new Account(id, "two", read.secret())))
                    .isInstanceOf(InvalidDataAccessApiUsageException.class)
                    .hasMessageContaining("Account.secret")
                    .hasMessageContaining("PATCH the other fields");
            assertThat(repository.findById(id).orElseThrow().label()).isEqualTo("one");
        }
    }
}
