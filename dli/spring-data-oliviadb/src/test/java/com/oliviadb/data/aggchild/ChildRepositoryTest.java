// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggchild;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.oliviadb.client.OliviaDbException;
import com.oliviadb.client.dsl.CanDelete;
import com.oliviadb.client.dsl.CanGet;
import com.oliviadb.client.dsl.CanInsert;
import com.oliviadb.client.dsl.CanList;
import com.oliviadb.client.dsl.CollPath;
import com.oliviadb.client.dsl.FieldType;
import com.oliviadb.client.dsl.ModelType;
import com.oliviadb.client.dsl.NodePath;
import com.oliviadb.client.dsl.Path;
import com.oliviadb.data.aggregate.AggregateMapping;
import com.oliviadb.data.aggregate.ChildRepository;
import com.oliviadb.data.aggregate.EnableAggregateRepositories;
import com.oliviadb.spring.client.AggregateTemplate;
import com.oliviadb.spring.client.AggregateTransactionManager;
import com.oliviadb.spring.client.OliviaDbClientAutoConfiguration;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan.Filter;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * OliviaDB/oliviadb#327: a {@link ChildRepository} for {@code Shelf/Book} of the shared SDK schema
 * ({@code tools/sdk.olv}: the profile grants get, list, insert and delete of a book, and update of
 * its price only). What the server answers is what the assertions say; what the mapping lacks is
 * refused by name, not with a 403.
 */
class ChildRepositoryTest {
    record BookId(String shelf, String isbn) {}

    /** A generated child model keeps the node's {@code path} (the row's), so its id can be read from it. */
    record ShelfBook(Path path, String isbn, String title, BigDecimal price) {
        static final ModelType<ShelfBook> TYPE = ModelType.<ShelfBook>of(
                        "Shelf/Book", "sha256:7c3e40f04a71b67847bb95d44a41baa1bfd112745ccd17ca00d21f405bf13af6")
                .key("isbn", FieldType.string(13))
                .field(1, "title", FieldType.string(80))
                .field(2, "price", FieldType.decimal(9, 2))
                .build(row -> new ShelfBook(row.path(), row.str("isbn"), row.str("title"), row.decimal("price")));

        static BookId idOf(ShelfBook book) {
            String[] levels = book.path().text().split("/");
            return new BookId(levels[1], levels[3]);
        }
    }

    public record NewBook(String isbn, String title, BigDecimal price) {}

    record Shelf(String id, String label, int count) {
        static final ModelType<Shelf> TYPE = ModelType.<Shelf>of(
                        "Shelf", "sha256:f4ed0c00aa38967bf3950edf7f24f8a2c90bee02b76dafe62818192b4c09425c")
                .key("id", FieldType.string(16))
                .field(1, "label", FieldType.string(40))
                .field(2, "count", FieldType.INT32)
                .build(row -> new Shelf(row.str("id"), row.str("label"), row.int32("count")));
    }

    public record NewShelf(String id, String label, int count) {}

    record ShelfColl() implements CollPath<Shelf, NewShelf>, CanInsert {
        @Override
        public Path path() {
            return Path.root("Shelf");
        }

        @Override
        public ModelType<Shelf> type() {
            return Shelf.TYPE;
        }
    }

    record ShelfNode(Path path) implements NodePath<Shelf>, CanGet, CanDelete {
        @Override
        public ModelType<Shelf> type() {
            return Shelf.TYPE;
        }
    }

    record BookColl(Path path) implements CollPath<ShelfBook, NewBook>, CanList, CanInsert {
        @Override
        public ModelType<ShelfBook> type() {
            return ShelfBook.TYPE;
        }
    }

    record BookNode(Path path) implements NodePath<ShelfBook>, CanGet, CanDelete {
        @Override
        public ModelType<ShelfBook> type() {
            return ShelfBook.TYPE;
        }
    }

    static Path shelfPath(String shelf) {
        return Path.root("Shelf").level(Path.levelOf(shelf));
    }

    interface Books extends ChildRepository<ShelfBook, BookId, String> {}

    static AggregateMapping<ShelfBook, BookId> mapping(boolean withDelete) {
        var m = AggregateMapping.child(
                ShelfBook.class,
                BookId.class,
                String.class,
                "isbn",
                ShelfBook::idOf,
                BookId::shelf,
                id -> new BookNode(shelfPath(id.shelf()).child("Book").level(Path.levelOf(id.isbn()))),
                shelf -> new BookColl(shelfPath(shelf).child("Book")),
                b -> new NewBook(b.isbn(), b.title(), b.price()));
        return withDelete
                ? m.withDelete(
                        id -> new BookNode(shelfPath(id.shelf()).child("Book").level(Path.levelOf(id.isbn()))))
                : m;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAggregateRepositories(
            considerNestedRepositories = true,
            excludeFilters = @Filter(type = FilterType.ASSIGNABLE_TYPE, classes = ShelfAsChild.class))
    static class Repositories {
        @Bean
        AggregateMapping<ShelfBook, BookId> books() {
            return mapping(true);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAggregateRepositories(
            considerNestedRepositories = true,
            excludeFilters = @Filter(type = FilterType.ASSIGNABLE_TYPE, classes = ShelfAsChild.class))
    static class ReadOnlyDelete {
        @Bean
        AggregateMapping<ShelfBook, BookId> books() {
            return mapping(false);
        }
    }

    private ApplicationContextRunner context() {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(OliviaDbClientAutoConfiguration.class));
    }

    private ApplicationContextRunner live(Class<?> config) {
        return context()
                .withUserConfiguration(config)
                .withPropertyValues(
                        "oliviadb.client.url=" + System.getenv("OLIVIADB_SERVER_URL"),
                        "oliviadb.client.api-key=" + System.getenv("OLIVIADB_API_KEY"),
                        "oliviadb.client.ca-file=" + System.getenv().getOrDefault("OLIVIADB_CA_FILE", ""));
    }

    @Test
    void aRepositoryThatExtendsChildRepositoryOnAMappingOfARootIsRefused() {
        context()
                .withUserConfiguration(RootMappingForChildRepository.class)
                .withPropertyValues("oliviadb.client.url=http://localhost:9", "oliviadb.client.api-key=fixture")
                .run(ctx -> {
                    assertThat(ctx).hasFailed();
                    assertThat(ctx.getStartupFailure())
                            .hasStackTraceContaining("is a ChildRepository")
                            .hasStackTraceContaining("AggregateMapping.child");
                });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAggregateRepositories(
            considerNestedRepositories = true,
            excludeFilters = @Filter(type = FilterType.ASSIGNABLE_TYPE, classes = Books.class))
    static class RootMappingForChildRepository {
        @Bean
        AggregateMapping<Shelf, String> shelves() {
            return AggregateMapping.appendOnly(
                    Shelf.class,
                    String.class,
                    "id",
                    Shelf::id,
                    id -> new ShelfNode(shelfPath(id)),
                    new RootColl(),
                    s -> new NewShelf(s.id(), s.label(), s.count()));
        }
    }

    record RootColl() implements CollPath<Shelf, NewShelf>, CanList, CanInsert {
        @Override
        public Path path() {
            return Path.root("Shelf");
        }

        @Override
        public ModelType<Shelf> type() {
            return Shelf.TYPE;
        }
    }

    interface ShelfAsChild extends ChildRepository<Shelf, String, String> {}

    @Test
    void saveOfAChildWithoutAParentRefusesWithAnErrorNamingInsert() {
        context()
                .withUserConfiguration(Repositories.class)
                .withPropertyValues("oliviadb.client.url=http://localhost:9", "oliviadb.client.api-key=fixture")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    Books books = ctx.getBean(Books.class);
                    var builtInCode = new ShelfBook(null, "1", "first", new BigDecimal("1.00"));
                    assertThatThrownBy(() -> books.save(builtInCode))
                            .isInstanceOf(IllegalArgumentException.class)
                            .hasMessageContaining("insert(parent, entity)");
                    assertThatThrownBy(() -> books.saveAll(List.of(builtInCode)))
                            .isInstanceOf(IllegalArgumentException.class)
                            .hasMessageContaining("insert(parent, entity)");
                    assertThatThrownBy(() -> books.insert(null, builtInCode))
                            .isInstanceOf(IllegalArgumentException.class)
                            .hasMessageContaining("parent");
                    assertThatThrownBy(() -> books.insert("s1", null))
                            .isInstanceOf(IllegalArgumentException.class)
                            .hasMessageContaining("entity");
                });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAggregateRepositories(
            considerNestedRepositories = true,
            excludeFilters = @Filter(type = FilterType.ASSIGNABLE_TYPE, classes = ShelfAsChild.class))
    static class NullableIdMapping {
        @Bean
        AggregateMapping<ShelfBook, BookId> books() {
            return AggregateMapping.child(
                    ShelfBook.class,
                    BookId.class,
                    String.class,
                    "isbn",
                    b -> b.path() == null ? null : ShelfBook.idOf(b),
                    BookId::shelf,
                    id -> new BookNode(shelfPath(id.shelf()).child("Book").level(Path.levelOf(id.isbn()))),
                    shelf -> new BookColl(shelfPath(shelf).child("Book")),
                    b -> new NewBook(b.isbn(), b.title(), b.price()));
        }
    }

    @Test
    void saveOfAChildWhoseIdFunctionReturnsNullRefusesNamingInsert() {
        context()
                .withUserConfiguration(NullableIdMapping.class)
                .withPropertyValues("oliviadb.client.url=http://localhost:9", "oliviadb.client.api-key=fixture")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    Books books = ctx.getBean(Books.class);
                    var builtInCode = new ShelfBook(null, "1", "first", new BigDecimal("1.00"));
                    assertThatThrownBy(() -> books.save(builtInCode))
                            .isInstanceOf(IllegalArgumentException.class)
                            .hasMessageContaining("insert(parent, entity)");
                });
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_SERVER_URL", matches = ".+")
    void insertWithParentHandlesNewUnknownParentExistingChildAndTransactions() {
        String tag = UUID.randomUUID().toString().substring(0, 6);
        String shelf = "i" + tag + "s1";
        String txShelf = "i" + tag + "tx";
        String missing = "i" + tag + "no";
        String isbn1 = tag + "-1";
        String isbn2 = tag + "-2";
        String isbn3 = tag + "-3";
        String isbnOrphan = tag + "-0";
        String txIsbn1 = tag + "-t1";
        String txIsbn2 = tag + "-t2";
        String txIsbn3 = tag + "-t3";
        String txIsbn4 = tag + "-t4";
        String txIsbn5 = tag + "-t5";
        String txIsbn9 = tag + "-t9";
        live(Repositories.class).run(ctx -> {
            assertThat(ctx).hasNotFailed().hasSingleBean(Books.class);
            Books books = ctx.getBean(Books.class);
            AggregateTemplate<?> template = ctx.getBean(AggregateTemplate.class);
            var tx = new TransactionTemplate(ctx.getBean(AggregateTransactionManager.class));

            try {
                template.insert(new ShelfColl(), new NewShelf(shelf, "s1", 0));

                // New child models built in code (path == null): inserted with explicit parent.
                var one = new ShelfBook(null, isbn1, "first", new BigDecimal("1.00"));
                var two = new ShelfBook(null, isbn2, "second", new BigDecimal("2.00"));
                var three = new ShelfBook(null, isbn3, "third", new BigDecimal("3.00"));
                assertThat(books.insert(shelf, one)).isEqualTo(one);
                assertThat(books.insertAll(shelf, List.of(two, three))).containsExactly(two, three);
                assertThat(books.findAllByParent(shelf))
                        .extracting(ShelfBook::isbn)
                        .containsExactly(isbn1, isbn2, isbn3);
                ShelfBook read = books.findById(new BookId(shelf, isbn1)).orElseThrow();
                assertThat(read.path()).isNotNull();
                assertThat(read.title()).isEqualTo("first");

                // Unknown parent: 404 translated to DataRetrievalFailureException (NotFoundException cause).
                var orphan = new ShelfBook(null, isbnOrphan, "orphan", new BigDecimal("1.00"));
                assertThatThrownBy(() -> books.insert(missing, orphan))
                        .isInstanceOf(DataRetrievalFailureException.class)
                        .hasCauseInstanceOf(OliviaDbException.NotFoundException.class);
                assertThatThrownBy(() -> books.insertAll(missing, List.of(orphan)))
                        .isInstanceOf(DataRetrievalFailureException.class)
                        .hasCauseInstanceOf(OliviaDbException.NotFoundException.class);
                assertThat(books.findAllByParent(missing)).isEmpty();

                // Existing child: insert with built-in-code model, insert with read model, and save with read model.
                assertThatThrownBy(() -> books.insert(shelf, new ShelfBook(null, isbn1, "dup", new BigDecimal("9.00"))))
                        .isInstanceOf(DuplicateKeyException.class);
                assertThatThrownBy(() -> books.insert(shelf, read)).isInstanceOf(DuplicateKeyException.class);
                assertThatThrownBy(() -> books.save(read)).isInstanceOf(DuplicateKeyException.class);
                assertThat(books.findById(new BookId(shelf, isbn1))
                                .orElseThrow()
                                .title())
                        .isEqualTo("first");

                // Inside a transaction: insert parent and new children atomically.
                tx.executeWithoutResult(status -> {
                    template.insert(new ShelfColl(), new NewShelf(txShelf, "tx", 0));
                    books.insert(txShelf, new ShelfBook(null, txIsbn1, "in-tx", new BigDecimal("4.00")));
                    books.insertAll(
                            txShelf,
                            List.of(
                                    new ShelfBook(null, txIsbn2, "in-tx-2", new BigDecimal("5.00")),
                                    new ShelfBook(null, txIsbn3, "in-tx-3", new BigDecimal("6.00"))));
                });
                assertThat(books.findAllByParent(txShelf))
                        .extracting(ShelfBook::isbn)
                        .containsExactly(txIsbn1, txIsbn2, txIsbn3);

                // Inside a rolled-back transaction: nothing is sent.
                assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
                            books.insert(txShelf, new ShelfBook(null, txIsbn9, "rolled-back", new BigDecimal("9.00")));
                            throw new IllegalStateException("rollback");
                        }))
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessage("rollback");
                assertThat(books.existsById(new BookId(txShelf, txIsbn9))).isFalse();

                // Inside a transaction that fails at commit (unknown parent / duplicate key): all or nothing.
                assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
                            books.insert(txShelf, new ShelfBook(null, txIsbn4, "good", new BigDecimal("4.00")));
                            books.insert(
                                    missing, new ShelfBook(null, isbnOrphan, "bad-parent", new BigDecimal("1.00")));
                        }))
                        .isInstanceOf(DataRetrievalFailureException.class);
                assertThat(books.existsById(new BookId(txShelf, txIsbn4))).isFalse();

                assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
                            books.insert(txShelf, new ShelfBook(null, txIsbn5, "good", new BigDecimal("5.00")));
                            books.insert(txShelf, new ShelfBook(null, txIsbn1, "dup-in-tx", new BigDecimal("1.00")));
                        }))
                        .isInstanceOf(DuplicateKeyException.class);
                assertThat(books.existsById(new BookId(txShelf, txIsbn5))).isFalse();
            } finally {
                template.deleteIfExists(new ShelfNode(shelfPath(shelf)));
                template.deleteIfExists(new ShelfNode(shelfPath(txShelf)));
            }
        });
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_SERVER_URL", matches = ".+")
    void booksAreInsertedReadListedUnderTheirShelfAndDeleted() {
        String prefix = "c" + UUID.randomUUID().toString().substring(0, 8);
        String a = prefix + "a";
        String b = prefix + "b";
        live(Repositories.class).run(ctx -> {
            assertThat(ctx).hasNotFailed().hasSingleBean(Books.class);
            Books books = ctx.getBean(Books.class);
            AggregateTemplate<?> template = ctx.getBean(AggregateTemplate.class);
            template.insert(new ShelfColl(), new NewShelf(a, "a", 0));
            template.insert(new ShelfColl(), new NewShelf(b, "b", 0));

            var one = new ShelfBook(shelfPath(a).child("Book").level("1"), "1", "first", new BigDecimal("1.00"));
            var two = new ShelfBook(shelfPath(a).child("Book").level("2"), "2", "second", new BigDecimal("2.00"));
            var three = new ShelfBook(shelfPath(a).child("Book").level("3"), "3", "third", new BigDecimal("3.00"));
            var other = new ShelfBook(shelfPath(b).child("Book").level("9"), "9", "other", new BigDecimal("9.00"));
            books.saveAll(List.of(two, one, three, other));

            var id = new BookId(a, "2");
            assertThat(books.existsById(id)).isTrue();
            assertThat(books.findById(id).orElseThrow().title()).isEqualTo("second");
            assertThat(books.findById(new BookId(b, "2"))).isEmpty();

            // under the parent, ascending key order, and only that parent's
            assertThat(books.findAllByParent(a)).extracting(ShelfBook::isbn).containsExactly("1", "2", "3");
            assertThat(books.findAllByParent(b)).extracting(ShelfBook::isbn).containsExactly("9");
            assertThat(books.findAllByParent(prefix + "none")).isEmpty();
            try (var stream = books.streamByParent(a)) {
                assertThat(stream.map(ShelfBook::isbn).toList()).containsExactly("1", "2", "3");
            }

            // a window of two, then the rest
            var first = books.findAllByParent(a, ScrollPosition.keyset(), Limit.of(2));
            assertThat(first.getContent()).extracting(ShelfBook::isbn).containsExactly("1", "2");
            assertThat(first.hasNext()).isTrue();
            var rest = books.findAllByParent(a, first.positionAt(first.size() - 1), Limit.of(2));
            assertThat(rest.getContent()).extracting(ShelfBook::isbn).containsExactly("3");
            assertThat(rest.hasNext()).isFalse();

            // save of a new book with an existing key
            assertThatThrownBy(() -> books.save(one)).isInstanceOf(DuplicateKeyException.class);

            books.deleteById(id);
            assertThat(books.findAllByParent(a)).extracting(ShelfBook::isbn).containsExactly("1", "3");
            books.delete(three);
            assertThat(books.findAllByParent(a)).extracting(ShelfBook::isbn).containsExactly("1");
            books.deleteById(new BookId(a, "absent")); // a delete of a missing node is ignored

            template.deleteIfExists(new ShelfNode(shelfPath(a)));
            template.deleteIfExists(new ShelfNode(shelfPath(b)));
        });
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_SERVER_URL", matches = ".+")
    void aDeleteTheMappingWasNotBoundWithIsRefusedByNameAndNothingIsDeleted() {
        String a = "d" + UUID.randomUUID().toString().substring(0, 8);
        live(ReadOnlyDelete.class).run(ctx -> {
            Books books = ctx.getBean(Books.class);
            AggregateTemplate<?> template = ctx.getBean(AggregateTemplate.class);
            template.insert(new ShelfColl(), new NewShelf(a, "a", 0));
            var one = new ShelfBook(shelfPath(a).child("Book").level("1"), "1", "first", new BigDecimal("1.00"));
            books.save(one);
            assertThatThrownBy(() -> books.deleteById(new BookId(a, "1")))
                    .isInstanceOf(UnsupportedOperationException.class)
                    .hasMessageContaining("delete")
                    .hasMessageContaining("delete grant");
            assertThat(books.findAllByParent(a)).hasSize(1);
            template.deleteIfExists(new ShelfNode(shelfPath(a)));
        });
    }
}
