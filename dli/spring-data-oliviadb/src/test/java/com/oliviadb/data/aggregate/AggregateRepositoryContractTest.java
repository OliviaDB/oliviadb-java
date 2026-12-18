// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.oliviadb.client.dsl.CanDelete;
import com.oliviadb.client.dsl.CanGet;
import com.oliviadb.client.dsl.CanInsert;
import com.oliviadb.client.dsl.CanList;
import com.oliviadb.client.dsl.CanUpdate;
import com.oliviadb.client.dsl.CollPath;
import com.oliviadb.client.dsl.FieldType;
import com.oliviadb.client.dsl.Many;
import com.oliviadb.client.dsl.ModelType;
import com.oliviadb.client.dsl.NodePath;
import com.oliviadb.client.dsl.Patch;
import com.oliviadb.client.dsl.Path;
import com.oliviadb.spring.client.AggregateTemplate;
import com.oliviadb.spring.client.AggregateTransactionManager;
import com.oliviadb.spring.client.OliviaDbClientAutoConfiguration;
import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan.Filter;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.transaction.support.TransactionTemplate;

/** Spring Data Commons repository contracts over the shared SDK schema, on both transports. */
public class AggregateRepositoryContractTest {
    interface Shelves extends AggregateRepository<Shelf, String> {
        List<Shelf> findByIdBetween(String lo, String hi);

        Optional<Shelf> findFirstByIdGreaterThan(String lo);

        List<Shelf> findByLabel(String label);
    }

    interface Unindexed extends AggregateRepository<Shelf, String> {
        List<Shelf> findByCount(int count);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAggregateRepositories(
            considerNestedRepositories = true,
            excludeFilters = @Filter(type = FilterType.ASSIGNABLE_TYPE, classes = Unindexed.class))
    static class Repositories {
        @Bean
        AggregateMapping<Shelf, String> shelves() {
            return mapping();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAggregateRepositories(
            considerNestedRepositories = true,
            excludeFilters = @Filter(type = FilterType.ASSIGNABLE_TYPE, classes = Shelves.class))
    static class InvalidRepositories {
        @Bean
        AggregateMapping<Shelf, String> shelves() {
            return mapping();
        }
    }

    static AggregateMapping<Shelf, String> mapping() {
        return AggregateMapping.of(
                        Shelf.class,
                        String.class,
                        "id",
                        Shelf::id,
                        Shelf::key,
                        new ShelfColl(),
                        row -> new NewShelf(row.id(), row.label(), row.count()))
                .withKeyRanges(Comparator.naturalOrder()) // test keys are ASCII
                .withManyIndex("label", String.class, label -> Many.of("shelves_by_label", Shelf.TYPE, label))
                .withReadVersion(Shelf::readVersion);
    }

    private ApplicationContextRunner context() {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(OliviaDbClientAutoConfiguration.class));
    }

    @Test
    void refusesQueryThatWouldNeedAnUnindexedScan() {
        context()
                .withUserConfiguration(InvalidRepositories.class)
                .withPropertyValues("oliviadb.client.url=http://localhost:9", "oliviadb.client.api-key=fixture")
                .run(ctx -> {
                    assertThat(ctx).hasFailed();
                    assertThat(ctx.getStartupFailure())
                            .hasStackTraceContaining("findByCount")
                            .hasStackTraceContaining("missing index binding for count");
                });
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_SERVER_URL", matches = ".+")
    void crudPagingAndDerivedQueriesOnHttp() {
        live(false);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_NATIVE_TLS", matches = "1")
    void crudPagingAndDerivedQueriesOnNative() {
        live(true);
    }

    private void live(boolean nativeProtocol) {
        String address = nativeProtocol
                ? "native-address=" + System.getenv("OLIVIADB_NATIVE_ADDR")
                : "url=" + System.getenv("OLIVIADB_SERVER_URL");
        context()
                .withUserConfiguration(Repositories.class)
                .withPropertyValues(
                        "oliviadb.client." + address,
                        "oliviadb.client.api-key=" + System.getenv("OLIVIADB_API_KEY"),
                        "oliviadb.client.ca-file=" + System.getenv().getOrDefault("OLIVIADB_CA_FILE", ""))
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed().hasSingleBean(Shelves.class);
                    Shelves shelves = ctx.getBean(Shelves.class);
                    AggregateTemplate<?> template = ctx.getBean(AggregateTemplate.class);
                    var tx = new TransactionTemplate(ctx.getBean(AggregateTransactionManager.class));
                    String prefix = "r" + UUID.randomUUID().toString().substring(0, 8);
                    String a = prefix + "1";
                    String b = prefix + "2";
                    String c = prefix + "3";
                    String label = "label-" + prefix;
                    var first = new Shelf(a, label, 0, null);
                    var second = new Shelf(b, label, 1, null);
                    long before = shelves.count();
                    assertThat(shelves.findById(c)).isEmpty();
                    assertThat(shelves.saveAll(List.of(first, second))).containsExactly(first, second);
                    assertThat(shelves.count()).isEqualTo(before + 2);
                    assertThat(shelves.findByLabel(label)).containsExactlyInAnyOrder(first, second);
                    assertThat(shelves.findByIdBetween(a, b)).containsExactly(first, second);
                    assertThat(shelves.findByIdBetween(prefix + "0", b)).containsExactly(first, second);
                    assertThat(shelves.findByIdBetween(b, a)).isEmpty();
                    assertThat(shelves.findFirstByIdGreaterThan(a)).contains(second);

                    var bookPath = new BookColl(Shelf.key(a).path().child("Book"));
                    template.insert(bookPath, new NewBook("1", "first", new BigDecimal("1.00")));
                    long version = template.getVersioned(Shelf.key(a)).version();
                    var changed = new Shelf(a, "changed", 25, version);
                    assertThat(shelves.save(changed)).isSameAs(changed);
                    assertThat(template.get(new BookNode(bookPath.path().level("1")))
                                    .title())
                            .isEqualTo("first");
                    assertThatThrownBy(() -> shelves.save(new Shelf(a, "stale", 500, version)))
                            .isInstanceOf(OptimisticLockingFailureException.class);
                    assertThat(shelves.findById(a).orElseThrow().count()).isEqualTo(25);
                    // A child posted after the read is a change of the aggregate: the version guard of
                    // a save or a delete of the root covers the subtree (OliviaDB/oliviadb#250).
                    long read = template.getVersioned(Shelf.key(a)).version();
                    template.insert(bookPath, new NewBook("2", "second", new BigDecimal("2.00")));
                    assertThatThrownBy(() -> shelves.save(new Shelf(a, "after a child", 7, read)))
                            .isInstanceOf(OptimisticLockingFailureException.class);
                    assertThat(shelves.findById(a).orElseThrow().count()).isEqualTo(25);
                    assertThatThrownBy(() -> shelves.delete(new Shelf(a, "changed", 25, read)))
                            .isInstanceOf(OptimisticLockingFailureException.class);
                    assertThat(shelves.findById(a)).isPresent();
                    assertThat(shelves.findAllById(List.of(a, b, c)))
                            .extracting(Shelf::id)
                            .containsExactly(a, b);

                    var all = shelves.findAll(Sort.by("id"));
                    var page = shelves.findAll(PageRequest.of(1, 1, Sort.by("id")));
                    assertThat(page.getTotalElements()).isEqualTo(all.size());
                    assertThat(page.getContent()).containsExactly(all.get(1));
                    var slice = shelves.findSlice(PageRequest.of(0, 1));
                    assertThat(slice.getContent()).containsExactly(all.get(0));
                    assertThat(slice.hasNext()).isTrue();
                    assertThat(shelves.findSlice(PageRequest.of(all.size() - 1, 1))
                                    .hasNext())
                            .isFalse();
                    var cursor = shelves.findAllAfter(null, 1);
                    assertThat(cursor.nodes()).containsExactly(all.get(0));
                    assertThat(shelves.findAllAfter(cursor.next(), 1, cursor.version())
                                    .nodes())
                            .containsExactly(all.get(1));
                    try (var stream = shelves.streamAll()) {
                        assertThat(stream.limit(2).toList()).containsExactlyElementsOf(all.subList(0, 2));
                    }
                    assertThatIllegalArgumentException()
                            .isThrownBy(() -> shelves.findAll(Sort.by("label")))
                            .withMessageContaining("ascending id");
                    assertThatIllegalArgumentException()
                            .isThrownBy(() -> shelves.findAll(Sort.by("id").descending()));

                    assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
                                shelves.save(new Shelf(c, label, 0, null));
                                throw new IllegalStateException("rollback");
                            }))
                            .isInstanceOf(IllegalStateException.class)
                            .hasMessage("rollback");
                    assertThat(shelves.existsById(c)).isFalse();

                    var tooMany = java.util.stream.IntStream.range(4, 9)
                            .mapToObj(i -> new Shelf(prefix + i, label, i, null))
                            .toList();
                    // 413 txn-too-large: the request is over the profile's bound, sending it again does not help
                    // (OliviaDB/oliviadb#249: InvalidDataAccessApiUsageException, not a lost connection).
                    assertThatThrownBy(() -> shelves.saveAll(tooMany))
                            .isInstanceOf(org.springframework.dao.InvalidDataAccessApiUsageException.class);
                    assertThat(shelves.findAllById(
                                    tooMany.stream().map(Shelf::id).toList()))
                            .isEmpty();

                    shelves.deleteAllById(List.of(a, c)); // missing ids are ignored
                    assertThat(template.find(new BookNode(bookPath.path().level("1"))))
                            .isEmpty();
                    shelves.delete(second);
                    assertThat(shelves.findAllById(List.of(a, b))).isEmpty();
                    assertThat(shelves.count()).isEqualTo(before);
                });
    }

    // Test descriptors match the generated root/child layout in tools/sdk.olv.
    public record Shelf(String id, String label, int count, Long readVersion) {
        static final ModelType<Shelf> TYPE = ModelType.<Shelf>of(
                        "Shelf", "sha256:f4ed0c00aa38967bf3950edf7f24f8a2c90bee02b76dafe62818192b4c09425c")
                .key("id", FieldType.string(16))
                .field(1, "label", FieldType.string(40))
                .field(2, "count", FieldType.INT32)
                .build(row -> new Shelf(row.str("id"), row.str("label"), row.int32("count"), null));

        static ShelfNode key(String id) {
            return new ShelfNode(Path.root("Shelf").level(Path.levelOf(id)));
        }
    }

    public record NewShelf(String id, String label, int count) {}

    record ShelfNode(Path path) implements NodePath<Shelf>, CanGet, CanUpdate<Patch>, CanDelete {
        @Override
        public ModelType<Shelf> type() {
            return Shelf.TYPE;
        }

        @Override
        public Patch patch() {
            return new Patch() {};
        }
    }

    record ShelfColl() implements CollPath<Shelf, NewShelf>, CanList, CanInsert, com.oliviadb.client.dsl.CanPut {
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
            return java.util.OptionalInt.of(100);
        }
    }

    public record Book(String isbn, String title, BigDecimal price) {
        static final ModelType<Book> TYPE = ModelType.<Book>of(
                        "Shelf/Book", "sha256:7c3e40f04a71b67847bb95d44a41baa1bfd112745ccd17ca00d21f405bf13af6")
                .key("isbn", FieldType.string(13))
                .field(1, "title", FieldType.string(80))
                .field(2, "price", FieldType.decimal(9, 2))
                .build(row -> new Book(row.str("isbn"), row.str("title"), row.decimal("price")));
    }

    public record NewBook(String isbn, String title, BigDecimal price) {}

    record BookColl(Path path) implements CollPath<Book, NewBook>, CanInsert {
        @Override
        public ModelType<Book> type() {
            return Book.TYPE;
        }
    }

    record BookNode(Path path) implements NodePath<Book>, CanGet {
        @Override
        public ModelType<Book> type() {
            return Book.TYPE;
        }
    }
}
