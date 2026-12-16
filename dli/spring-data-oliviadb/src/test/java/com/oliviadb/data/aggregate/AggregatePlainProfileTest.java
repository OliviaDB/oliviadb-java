// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.oliviadb.client.OliviaDbException;
import com.oliviadb.client.dsl.CanInsert;
import com.oliviadb.client.dsl.CanList;
import com.oliviadb.client.dsl.CanPut;
import com.oliviadb.client.dsl.CollPath;
import com.oliviadb.client.dsl.ModelType;
import com.oliviadb.client.dsl.Path;
import com.oliviadb.data.aggregate.AggregateRepositoryContractTest.NewShelf;
import com.oliviadb.data.aggregate.AggregateRepositoryContractTest.Shelf;
import com.oliviadb.spring.client.AggregateTemplate;
import com.oliviadb.spring.client.OliviaDbClientAutoConfiguration;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PermissionDeniedDataAccessException;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Window;

/**
 * OliviaDB/oliviadb#252, #250 and #249 on a normal service profile: the test server's {@code
 * sdk-plain} (tools/sdk.olv) has no {@code as_of allowed} and lists three nodes a page, so every
 * read of more than three shelves continues past the first page, the form that answered 403
 * ("profile does not allow reads as of a time"). The expected values are the shelves the test
 * wrote: the keys {@code prefix0..prefix7}, in key order.
 */
public class AggregatePlainProfileTest {
    interface PlainShelves extends AggregateRepository<Shelf, String> {
        List<Shelf> findByIdStartingWith(String prefix);

        List<Shelf> findByIdBetween(String from, String to);

        Window<Shelf> findByIdStartingWith(String prefix, ScrollPosition position, Limit limit);
    }

    record PlainColl() implements CollPath<Shelf, NewShelf>, CanList, CanInsert, CanPut {
        @Override
        public Path path() {
            return Path.root("Shelf");
        }

        @Override
        public ModelType<Shelf> type() {
            return Shelf.TYPE;
        }

        @Override
        public java.util.OptionalInt grantLimit() {
            return java.util.OptionalInt.of(3);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAggregateRepositories(
            considerNestedRepositories = true,
            excludeFilters =
                    @org.springframework.context.annotation.ComponentScan.Filter(
                            type = org.springframework.context.annotation.FilterType.ASSIGNABLE_TYPE,
                            classes = {
                                AggregateRepositoryContractTest.Shelves.class,
                                AggregateRepositoryContractTest.Unindexed.class
                            }))
    static class Repositories {
        @Bean
        AggregateMapping<Shelf, String> plainShelves() {
            return AggregateMapping.of(
                            Shelf.class,
                            String.class,
                            "id",
                            Shelf::id,
                            Shelf::key,
                            new PlainColl(),
                            row -> new NewShelf(row.id(), row.label(), row.count()))
                    .withKeyRanges(Comparator.naturalOrder());
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_PLAIN_KEY", matches = ".+")
    void derivedQueriesAndPagingWorkWithoutAsOfOnHttp() {
        live("url=" + System.getenv("OLIVIADB_SERVER_URL"));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_PLAIN_KEY", matches = ".+")
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_NATIVE_TLS", matches = "1")
    void derivedQueriesAndPagingWorkWithoutAsOfOnNative() {
        live("native-address=" + System.getenv("OLIVIADB_NATIVE_ADDR"));
    }

    private void live(String address) {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(OliviaDbClientAutoConfiguration.class))
                .withUserConfiguration(Repositories.class)
                .withPropertyValues(
                        "oliviadb.client." + address,
                        "oliviadb.client.api-key=" + System.getenv("OLIVIADB_PLAIN_KEY"),
                        "oliviadb.client.ca-file=" + System.getenv().getOrDefault("OLIVIADB_CA_FILE", ""))
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    PlainShelves shelves = ctx.getBean(PlainShelves.class);
                    AggregateTemplate<?> template = ctx.getBean(AggregateTemplate.class);
                    String prefix = "p" + UUID.randomUUID().toString().substring(0, 8);
                    List<String> ids =
                            IntStream.range(0, 8).mapToObj(i -> prefix + i).toList();

                    // The profile really refuses a read as of a version (else this test proves nothing).
                    assertThatThrownBy(() -> template.listing(new PlainColl())
                                    .limit(3)
                                    .asOf(1L)
                                    .send())
                            .isInstanceOfSatisfying(
                                    OliviaDbException.class,
                                    e -> assertThat(e.refusesAsOf()).isTrue());

                    long before = shelves.count();
                    for (String id : ids) {
                        shelves.save(new Shelf(id, "plain", Integer.parseInt(id.substring(prefix.length())), null));
                    }
                    try {
                        // count, findAll, streamAll, Pageable: pages of three, so five pages and more.
                        assertThat(shelves.count()).isEqualTo(before + 8);
                        assertThat(shelves.findAll())
                                .extracting(Shelf::id)
                                .containsAll(ids)
                                .hasSize((int) before + 8);
                        try (var stream = shelves.streamAll()) {
                            assertThat(stream.map(Shelf::id).filter(id -> id.startsWith(prefix)))
                                    .containsExactlyElementsOf(ids);
                        }
                        var second = shelves.findAll(PageRequest.of(1, 3));
                        assertThat(second.getTotalElements()).isEqualTo(before + 8);
                        assertThat(second.getContent()).hasSize(3);

                        // Derived queries: the pinned read of the lower endpoint and the continuations.
                        assertThat(shelves.findByIdStartingWith(prefix))
                                .extracting(Shelf::id)
                                .containsExactlyElementsOf(ids);
                        assertThat(shelves.findByIdBetween(prefix + "1", prefix + "6"))
                                .extracting(Shelf::id)
                                .containsExactlyElementsOf(ids.subList(1, 7));

                        // Window: the second page continues from the first one's position.
                        Window<Shelf> w1 = shelves.findByIdStartingWith(prefix, ScrollPosition.keyset(), Limit.of(3));
                        assertThat(w1).extracting(Shelf::id).containsExactlyElementsOf(ids.subList(0, 3));
                        Window<Shelf> w2 =
                                shelves.findByIdStartingWith(prefix, w1.positionAt(w1.size() - 1), Limit.of(3));
                        assertThat(w2).extracting(Shelf::id).containsExactlyElementsOf(ids.subList(3, 6));
                        assertThat(w2.hasNext()).isTrue();
                        Window<Shelf> all = shelves.findAll(ScrollPosition.keyset(), Limit.of(3));
                        assertThat(shelves.findAll(all.positionAt(all.size() - 1), Limit.of(3)))
                                .hasSize(3);

                        // A refusal is the same Spring exception outside a transaction as at a commit.
                        assertThatThrownBy(() -> shelves.findAllAfter(null, 3, 1L))
                                .isInstanceOf(PermissionDeniedDataAccessException.class)
                                .hasCauseInstanceOf(OliviaDbException.class);

                        // OliviaDB/oliviadb#250: a generated record carries no version, so save inserts
                        // and an existing key is refused; upsert is the call that overwrites.
                        assertThatThrownBy(() -> shelves.save(new Shelf(ids.get(0), "Intruder", 99, null)))
                                .isInstanceOf(DuplicateKeyException.class)
                                .hasMessageContaining("upsert");
                        assertThat(shelves.findById(ids.get(0)).orElseThrow().label())
                                .isEqualTo("plain");
                        shelves.upsert(new Shelf(ids.get(0), "Overwritten", 99, null));
                        assertThat(shelves.findById(ids.get(0)).orElseThrow().label())
                                .isEqualTo("Overwritten");
                        assertThat(shelves.findById(ids.get(0)).orElseThrow().count())
                                .isEqualTo(99);
                    } finally {
                        // One aggregate record a transaction on this profile (txn scope aggregate).
                        ids.forEach(shelves::deleteById);
                    }
                    assertThat(shelves.count()).isEqualTo(before);
                });
    }
}
