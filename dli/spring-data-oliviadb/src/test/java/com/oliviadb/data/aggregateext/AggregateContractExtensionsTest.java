// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregateext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.oliviadb.client.dsl.CanDelete;
import com.oliviadb.client.dsl.CanGet;
import com.oliviadb.client.dsl.CanInsert;
import com.oliviadb.client.dsl.CanList;
import com.oliviadb.client.dsl.CanPut;
import com.oliviadb.client.dsl.CanUpdate;
import com.oliviadb.client.dsl.Children;
import com.oliviadb.client.dsl.CollPath;
import com.oliviadb.client.dsl.FieldType;
import com.oliviadb.client.dsl.ModelType;
import com.oliviadb.client.dsl.NodePath;
import com.oliviadb.client.dsl.Patch;
import com.oliviadb.client.dsl.Path;
import com.oliviadb.data.aggregate.AggregateMapping;
import com.oliviadb.data.aggregate.AggregateRepository;
import com.oliviadb.data.aggregate.AggregateRepositoryFactoryBean;
import com.oliviadb.data.aggregate.EnableAggregateRepositories;
import com.oliviadb.spring.client.OliviaDbClientAutoConfiguration;
import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan.Filter;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.annotation.CreatedBy;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedBy;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.annotation.Version;
import org.springframework.data.auditing.DateTimeProvider;
import org.springframework.data.domain.AuditorAware;
import org.springframework.data.domain.KeysetScrollPosition;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Window;
import org.springframework.data.support.WindowIterator;

/**
 * Live-server and unit tests for Spring Data #113 completion: automatic {@code @Version},
 * auditing ({@code @CreatedDate}/{@code @LastModifiedDate}/{@code @CreatedBy}/{@code
 * @LastModifiedBy} via {@link AuditorAware}), {@code findByIdStartingWith}, {@link Window}/{@link
 * KeysetScrollPosition} scrolling, and {@code oliviadb codegen --lang java --spring}.
 */
public class AggregateContractExtensionsTest {

    // Record with @Version and auditing annotations (no manual withReadVersion configuration).
    public record AuditedShelf(
            String id,
            @LastModifiedBy String label,
            int count,
            @Version Long version,
            @CreatedDate Instant createdAt,
            @LastModifiedDate Instant modifiedAt,
            @CreatedBy String createdBy) {
        static final ModelType<AuditedShelf> TYPE = ModelType.<AuditedShelf>of(
                        "Shelf", "sha256:f4ed0c00aa38967bf3950edf7f24f8a2c90bee02b76dafe62818192b4c09425c")
                .key("id", FieldType.string(16))
                .field(1, "label", FieldType.string(40))
                .field(2, "count", FieldType.INT32)
                .build(row ->
                        new AuditedShelf(row.str("id"), row.str("label"), row.int32("count"), null, null, null, null));

        static AuditedNode key(String id) {
            return new AuditedNode(Path.root("Shelf").level(Path.levelOf(id)));
        }
    }

    public record NewAuditedShelf(String id, String label, int count) {}

    record AuditedNode(Path path) implements NodePath<AuditedShelf>, CanGet, CanUpdate<Patch>, CanDelete {
        @Override
        public ModelType<AuditedShelf> type() {
            return AuditedShelf.TYPE;
        }

        @Override
        public Patch patch() {
            return new Patch() {};
        }
    }

    record AuditedColl() implements CollPath<AuditedShelf, NewAuditedShelf>, CanList, CanInsert, CanPut {
        @Override
        public Path path() {
            return Path.root("Shelf");
        }

        @Override
        public ModelType<AuditedShelf> type() {
            return AuditedShelf.TYPE;
        }

        @Override
        public java.util.OptionalInt grantLimit() {
            return java.util.OptionalInt.of(100);
        }
    }

    // Mutable POJO with primitive long @Version and auditing annotations.
    public static final class MutableShelf {
        private final String id;
        private int count;

        @LastModifiedBy
        private String label;

        @Version
        private long version;

        @CreatedDate
        private Instant createdAt;

        @LastModifiedDate
        private Instant modifiedAt;

        @CreatedBy
        private String createdBy;

        static final ModelType<MutableShelf> TYPE = ModelType.<MutableShelf>of(
                        "Shelf", "sha256:f4ed0c00aa38967bf3950edf7f24f8a2c90bee02b76dafe62818192b4c09425c")
                .key("id", FieldType.string(16))
                .field(1, "label", FieldType.string(40))
                .field(2, "count", FieldType.INT32)
                .build(row -> new MutableShelf(row.str("id"), row.str("label"), row.int32("count")));

        public MutableShelf(String id, String label, int count) {
            this.id = id;
            this.label = label;
            this.count = count;
        }

        public String getId() {
            return id;
        }

        public String getLabel() {
            return label;
        }

        public int getCount() {
            return count;
        }

        public void setCount(int count) {
            this.count = count;
        }

        public long getVersion() {
            return version;
        }

        public void setVersion(long version) {
            this.version = version;
        }

        public Instant getCreatedAt() {
            return createdAt;
        }

        public Instant getModifiedAt() {
            return modifiedAt;
        }

        public String getCreatedBy() {
            return createdBy;
        }

        static MutableNode key(String id) {
            return new MutableNode(Path.root("Shelf").level(Path.levelOf(id)));
        }
    }

    record MutableNode(Path path) implements NodePath<MutableShelf>, CanGet, CanUpdate<Patch>, CanDelete {
        @Override
        public ModelType<MutableShelf> type() {
            return MutableShelf.TYPE;
        }

        @Override
        public Patch patch() {
            return new Patch() {};
        }
    }

    record MutableColl() implements CollPath<MutableShelf, NewAuditedShelf>, CanList, CanInsert, CanPut {
        @Override
        public Path path() {
            return Path.root("Shelf");
        }

        @Override
        public ModelType<MutableShelf> type() {
            return MutableShelf.TYPE;
        }

        @Override
        public java.util.OptionalInt grantLimit() {
            return java.util.OptionalInt.of(100);
        }
    }

    public record BadVersionShelf(String id, @Version String badVersion) {
        static final ModelType<BadVersionShelf> TYPE = ModelType.<BadVersionShelf>of(
                        "Shelf", "sha256:f4ed0c00aa38967bf3950edf7f24f8a2c90bee02b76dafe62818192b4c09425c")
                .key("id", FieldType.string(16))
                .build(row -> new BadVersionShelf(row.str("id"), null));

        static BadVersionNode key(String id) {
            return new BadVersionNode(Path.root("Shelf").level(Path.levelOf(id)));
        }
    }

    record BadVersionNode(Path path) implements NodePath<BadVersionShelf>, CanGet, CanUpdate<Patch>, CanDelete {
        @Override
        public ModelType<BadVersionShelf> type() {
            return BadVersionShelf.TYPE;
        }

        @Override
        public Patch patch() {
            return new Patch() {};
        }
    }

    record BadVersionColl() implements CollPath<BadVersionShelf, NewAuditedShelf>, CanList, CanInsert, CanPut {
        @Override
        public Path path() {
            return Path.root("Shelf");
        }

        @Override
        public ModelType<BadVersionShelf> type() {
            return BadVersionShelf.TYPE;
        }
    }

    interface AuditedShelves extends AggregateRepository<AuditedShelf, String> {
        List<AuditedShelf> findByIdStartingWith(String prefix);

        List<AuditedShelf> findTop2ByIdStartingWith(String prefix);

        Window<AuditedShelf> findByIdStartingWith(String prefix, ScrollPosition position, Limit limit);
    }

    interface MutableShelves extends AggregateRepository<MutableShelf, String> {}

    interface BadPrefixRepo extends AggregateRepository<AuditedShelf, String> {
        List<AuditedShelf> findByLabelStartingWith(String prefix);
    }

    interface MissingRangesPrefixRepo extends AggregateRepository<AuditedShelf, String> {
        List<AuditedShelf> findByIdStartingWith(String prefix);
    }

    static final AtomicReference<String> CURRENT_AUDITOR = new AtomicReference<>("alice");
    static final AtomicReference<Instant> CURRENT_TIME = new AtomicReference<>(Instant.parse("2026-01-10T10:00:00Z"));

    @Configuration(proxyBeanMethods = false)
    @EnableAggregateRepositories(
            considerNestedRepositories = true,
            excludeFilters =
                    @Filter(
                            type = FilterType.ASSIGNABLE_TYPE,
                            classes = {BadPrefixRepo.class, MissingRangesPrefixRepo.class}))
    static class ValidConfig {
        @Bean
        AggregateMapping<AuditedShelf, String> auditedMapping() {
            return AggregateMapping.of(
                            AuditedShelf.class,
                            String.class,
                            "id",
                            AuditedShelf::id,
                            AuditedShelf::key,
                            new AuditedColl(),
                            s -> new NewAuditedShelf(s.id(), s.label(), s.count()))
                    .withKeyRanges(Comparator.naturalOrder());
        }

        @Bean
        AggregateMapping<MutableShelf, String> mutableMapping() {
            return AggregateMapping.of(
                            MutableShelf.class,
                            String.class,
                            "id",
                            MutableShelf::getId,
                            MutableShelf::key,
                            new MutableColl(),
                            s -> new NewAuditedShelf(s.getId(), s.getLabel(), s.getCount()))
                    .withKeyRanges(Comparator.naturalOrder());
        }

        @Bean
        AuditorAware<String> auditorAware() {
            return () -> Optional.ofNullable(CURRENT_AUDITOR.get());
        }

        @Bean
        DateTimeProvider dateTimeProvider() {
            return () -> Optional.ofNullable(CURRENT_TIME.get());
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAggregateRepositories(
            considerNestedRepositories = true,
            excludeFilters =
                    @Filter(
                            type = FilterType.ASSIGNABLE_TYPE,
                            classes = {AuditedShelves.class, MutableShelves.class, MissingRangesPrefixRepo.class}))
    static class BadPrefixConfig {
        @Bean
        AggregateMapping<AuditedShelf, String> auditedMapping() {
            return AggregateMapping.of(
                            AuditedShelf.class,
                            String.class,
                            "id",
                            AuditedShelf::id,
                            AuditedShelf::key,
                            new AuditedColl(),
                            s -> new NewAuditedShelf(s.id(), s.label(), s.count()))
                    .withKeyRanges(Comparator.naturalOrder());
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAggregateRepositories(
            considerNestedRepositories = true,
            excludeFilters =
                    @Filter(
                            type = FilterType.ASSIGNABLE_TYPE,
                            classes = {AuditedShelves.class, MutableShelves.class, BadPrefixRepo.class}))
    static class MissingRangesConfig {
        @Bean
        AggregateMapping<AuditedShelf, String> auditedMapping() {
            return AggregateMapping.of(
                    AuditedShelf.class,
                    String.class,
                    "id",
                    AuditedShelf::id,
                    AuditedShelf::key,
                    new AuditedColl(),
                    s -> new NewAuditedShelf(s.id(), s.label(), s.count()));
        }
    }

    private ApplicationContextRunner context() {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(OliviaDbClientAutoConfiguration.class));
    }

    @Test
    void rejectsNonLongVersionPropertyAtMappingCreation() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> AggregateMapping.of(
                        BadVersionShelf.class,
                        String.class,
                        "id",
                        BadVersionShelf::id,
                        BadVersionShelf::key,
                        new BadVersionColl(),
                        s -> new NewAuditedShelf(s.id(), "", 0)))
                .withMessageContaining("@Version")
                .withMessageContaining("badVersion");
    }

    @Test
    void rejectsStartingWithOnNonKeyPropertyAndWithoutKeyRanges() {
        context()
                .withUserConfiguration(BadPrefixConfig.class)
                .withPropertyValues("oliviadb.client.url=http://localhost:9", "oliviadb.client.api-key=fixture")
                .run(ctx -> {
                    assertThat(ctx).hasFailed();
                    assertThat(ctx.getStartupFailure())
                            .hasStackTraceContaining("findByLabelStartingWith")
                            .hasStackTraceContaining("missing String key range binding for label");
                });
        context()
                .withUserConfiguration(MissingRangesConfig.class)
                .withPropertyValues("oliviadb.client.url=http://localhost:9", "oliviadb.client.api-key=fixture")
                .run(ctx -> {
                    assertThat(ctx).hasFailed();
                    assertThat(ctx.getStartupFailure())
                            .hasStackTraceContaining("findByIdStartingWith")
                            .hasStackTraceContaining("withKeyRanges");
                });
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_SERVER_URL", matches = ".+")
    void versionAuditingPrefixAndWindowScrollOnHttp() {
        runLive(false);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_NATIVE_TLS", matches = "1")
    void versionAuditingPrefixAndWindowScrollOnNative() {
        runLive(true);
    }

    private void runLive(boolean nativeProtocol) {
        String address = nativeProtocol
                ? "native-address=" + System.getenv("OLIVIADB_NATIVE_ADDR")
                : "url=" + System.getenv("OLIVIADB_SERVER_URL");
        context()
                .withUserConfiguration(ValidConfig.class)
                .withPropertyValues(
                        "oliviadb.client." + address,
                        "oliviadb.client.api-key=" + System.getenv("OLIVIADB_API_KEY"),
                        "oliviadb.client.ca-file=" + System.getenv().getOrDefault("OLIVIADB_CA_FILE", ""))
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    AuditedShelves shelves = ctx.getBean(AuditedShelves.class);
                    MutableShelves mutable = ctx.getBean(MutableShelves.class);

                    // 1. Automatic @Version and auditing on immutable Java record.
                    String tag = "v" + UUID.randomUUID().toString().substring(0, 7);
                    Instant t1 = Instant.parse("2026-02-01T08:00:00Z");
                    Instant t2 = Instant.parse("2026-02-01T09:30:00Z");
                    CURRENT_AUDITOR.set("alice");
                    CURRENT_TIME.set(t1);

                    AuditedShelf created = shelves.save(new AuditedShelf(tag, "ignored", 10, null, null, null, null));
                    assertThat(created.version()).isNotNull().isPositive();
                    assertThat(created.createdAt()).isEqualTo(t1);
                    assertThat(created.modifiedAt()).isEqualTo(t1);
                    assertThat(created.createdBy()).isEqualTo("alice");
                    assertThat(created.label()).isEqualTo("alice");

                    AuditedShelf readBack = shelves.findById(tag).orElseThrow();
                    assertThat(readBack.version()).isEqualTo(created.version());
                    assertThat(readBack.label()).isEqualTo("alice");

                    CURRENT_AUDITOR.set("bob");
                    CURRENT_TIME.set(t2);
                    AuditedShelf updated = shelves.save(new AuditedShelf(
                            tag,
                            created.label(),
                            20,
                            created.version(),
                            created.createdAt(),
                            created.modifiedAt(),
                            created.createdBy()));
                    assertThat(updated.version()).isGreaterThan(created.version());
                    assertThat(updated.createdAt()).isEqualTo(t1);
                    assertThat(updated.createdBy()).isEqualTo("alice");
                    assertThat(updated.modifiedAt()).isEqualTo(t2);
                    assertThat(updated.label()).isEqualTo("bob");
                    assertThat(shelves.findById(tag).orElseThrow().label()).isEqualTo("bob");

                    // Stale @Version fails on save and delete with OptimisticLockingFailureException.
                    assertThatThrownBy(() -> shelves.save(
                                    new AuditedShelf(tag, "stale", 99, created.version(), t1, t1, "alice")))
                            .isInstanceOf(OptimisticLockingFailureException.class);
                    assertThatThrownBy(() -> shelves.delete(created))
                            .isInstanceOf(OptimisticLockingFailureException.class);
                    assertThat(shelves.findById(tag).orElseThrow().count()).isEqualTo(20);

                    // A new entity (null @Version) is inserted and fails on an existing key; it is not an
                    // upsert. Spring Data Commons, "Entity State Detection Strategies": a null Version
                    // property marks the entity as new, and a new entity is persisted, as JPA's persist.
                    // https://docs.spring.io/spring-data/commons/reference/is-new-state-detection.html
                    assertThatThrownBy(() -> shelves.save(new AuditedShelf(tag, "dup", 1, null, null, null, null)))
                            .isInstanceOf(DuplicateKeyException.class);
                    assertThatThrownBy(() ->
                                    shelves.saveAll(List.of(new AuditedShelf(tag, "dup", 1, null, null, null, null))))
                            .isInstanceOf(DuplicateKeyException.class);
                    assertThat(shelves.findById(tag).orElseThrow().count()).isEqualTo(20);

                    // 2. Mutable POJO with primitive long @Version and auditing.
                    String mutId = "m" + UUID.randomUUID().toString().substring(0, 7);
                    CURRENT_AUDITOR.set("carol");
                    CURRENT_TIME.set(t1);
                    MutableShelf pojo = new MutableShelf(mutId, "init", 1);
                    mutable.save(pojo);
                    long v1 = pojo.getVersion();
                    assertThat(v1).isPositive();
                    assertThat(pojo.getCreatedBy()).isEqualTo("carol");
                    assertThat(pojo.getCreatedAt()).isEqualTo(t1);
                    assertThat(pojo.getLabel()).isEqualTo("carol");

                    CURRENT_AUDITOR.set("dave");
                    CURRENT_TIME.set(t2);
                    pojo.setCount(2);
                    mutable.save(pojo);
                    assertThat(pojo.getVersion()).isGreaterThan(v1);
                    assertThat(pojo.getCreatedBy()).isEqualTo("carol");
                    assertThat(pojo.getCreatedAt()).isEqualTo(t1);
                    assertThat(pojo.getModifiedAt()).isEqualTo(t2);
                    assertThat(pojo.getLabel()).isEqualTo("dave");

                    MutableShelf stalePojo = new MutableShelf(mutId, "old", 3);
                    stalePojo.setVersion(v1);
                    assertThatThrownBy(() -> mutable.save(stalePojo))
                            .isInstanceOf(OptimisticLockingFailureException.class);
                    // A primitive version of 0 is a new entity too: it fails on the stored key.
                    assertThatThrownBy(() -> mutable.save(new MutableShelf(mutId, "again", 4)))
                            .isInstanceOf(DuplicateKeyException.class);
                    mutable.delete(pojo);

                    // 3. findByIdStartingWith (exact match on prefix, multiple keys, TopN, empty).
                    String pfx = "p" + UUID.randomUUID().toString().substring(0, 6);
                    String other = "q" + pfx.substring(1);
                    List<String> seededIds = List.of(pfx, pfx + "1", pfx + "2", pfx + "3", other + "1");
                    for (int i = 0; i < seededIds.size(); i++) {
                        shelves.save(new AuditedShelf(seededIds.get(i), "lbl", i, null, null, null, null));
                    }
                    try {
                        List<AuditedShelf> prefixed = shelves.findByIdStartingWith(pfx);
                        assertThat(prefixed)
                                .extracting(AuditedShelf::id)
                                .containsExactly(pfx, pfx + "1", pfx + "2", pfx + "3");
                        assertThat(prefixed)
                                .allSatisfy(
                                        s -> assertThat(s.version()).isNotNull().isPositive());
                        // A listed node carries the version of the listing's snapshot, the version it was
                        // read as it is (the server states no other per-node version: GET answers the
                        // snapshot's too). Writing it conditions on that: a change after the read is a
                        // conflict, an unchanged node is written.
                        AuditedShelf listedStale = prefixed.get(0);
                        AuditedShelf listedFresh = prefixed.get(1);
                        AuditedShelf cur = shelves.findById(pfx).orElseThrow(); // someone else changes the first node
                        shelves.save(new AuditedShelf(
                                cur.id(),
                                cur.label(),
                                99,
                                cur.version(),
                                cur.createdAt(),
                                cur.modifiedAt(),
                                cur.createdBy()));
                        assertThatThrownBy(() -> shelves.save(listedStale))
                                .isInstanceOf(OptimisticLockingFailureException.class);
                        assertThat(shelves.save(listedFresh).version()).isGreaterThan(listedFresh.version());
                        assertThat(shelves.findTop2ByIdStartingWith(pfx))
                                .extracting(AuditedShelf::id)
                                .containsExactly(pfx, pfx + "1");
                        assertThat(shelves.findByIdStartingWith("zzz" + pfx)).isEmpty();
                        assertThat(shelves.findByIdStartingWith(""))
                                .extracting(AuditedShelf::id)
                                .contains(pfx, other + "1");

                        // 4. Window + KeysetScrollPosition + WindowIterator on findByIdStartingWith.
                        Window<AuditedShelf> w1 =
                                shelves.findByIdStartingWith(pfx, ScrollPosition.keyset(), Limit.of(2));
                        assertThat(w1.getContent()).extracting(AuditedShelf::id).containsExactly(pfx, pfx + "1");
                        assertThat(w1.hasNext()).isTrue();
                        assertThat(w1.isLast()).isFalse();
                        ScrollPosition pos1 = w1.positionAt(1);
                        assertThat(pos1).isInstanceOf(KeysetScrollPosition.class);
                        KeysetScrollPosition ksp = (KeysetScrollPosition) pos1;
                        assertThat(ksp.getKeys().get("id")).isEqualTo(pfx + "1");
                        assertThat(ksp.getKeys().get("_cursor")).isEqualTo(pfx + "1");

                        Window<AuditedShelf> w2 = shelves.findByIdStartingWith(pfx, pos1, Limit.of(2));
                        assertThat(w2.getContent()).extracting(AuditedShelf::id).containsExactly(pfx + "2", pfx + "3");
                        assertThat(w2.hasNext()).isFalse();
                        assertThat(w2.isLast()).isTrue();

                        List<String> iterated = new ArrayList<>();
                        WindowIterator<AuditedShelf> it = WindowIterator.of(
                                        pos -> shelves.findByIdStartingWith(pfx, pos, Limit.of(2)))
                                .startingAt(ScrollPosition.keyset());
                        it.forEachRemaining(s -> iterated.add(s.id()));
                        assertThat(iterated).containsExactly(pfx, pfx + "1", pfx + "2", pfx + "3");

                        // 5. Window + KeysetScrollPosition & OffsetScrollPosition on findAll.
                        List<String> allIds =
                                shelves.findAll().stream().map(AuditedShelf::id).toList();
                        List<String> scrolledAll = new ArrayList<>();
                        WindowIterator<AuditedShelf> allIt = WindowIterator.of(pos -> shelves.findAll(pos, Limit.of(2)))
                                .startingAt(ScrollPosition.keyset());
                        allIt.forEachRemaining(s -> scrolledAll.add(s.id()));
                        assertThat(scrolledAll).containsExactlyElementsOf(allIds);

                        // Manual KeysetScrollPosition with just the id key resumes after that id.
                        Window<AuditedShelf> afterFirst =
                                shelves.findAll(ScrollPosition.forward(Map.of("id", pfx)), Limit.of(2));
                        assertThat(afterFirst.getContent())
                                .extracting(AuditedShelf::id)
                                .containsExactly(pfx + "1", pfx + "2");

                        // OffsetScrollPosition works via WindowIterator as well.
                        List<String> offsetIds = new ArrayList<>();
                        WindowIterator<AuditedShelf> offsetIt = WindowIterator.of(
                                        pos -> shelves.findByIdStartingWith(pfx, pos, Limit.of(2)))
                                .startingAt(ScrollPosition.offset());
                        offsetIt.forEachRemaining(s -> offsetIds.add(s.id()));
                        assertThat(offsetIds).containsExactly(pfx, pfx + "1", pfx + "2", pfx + "3");

                        // Backward KeysetScrollPosition is refused clearly.
                        assertThatIllegalArgumentException()
                                .isThrownBy(() ->
                                        shelves.findAll(ScrollPosition.backward(Map.of("id", pfx + "1")), Limit.of(2)))
                                .withMessageContaining("forward");
                    } finally {
                        seededIds.forEach(shelves::deleteById);
                        shelves.delete(updated);
                    }
                });
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_CLI", matches = ".+")
    @EnabledIfEnvironmentVariable(named = "OLIVIADB_SERVER_URL", matches = ".+")
    void codegenSpringProducesWorkingRepositoryAndMappingAgainstLiveServer(@TempDir java.nio.file.Path tempDir)
            throws Exception {
        java.nio.file.Path schema =
                java.nio.file.Path.of("../../tools/sdk.olv").toAbsolutePath().normalize();
        assertThat(schema).exists();
        java.nio.file.Path srcDir = tempDir.resolve("src");
        java.nio.file.Path outDir = tempDir.resolve("classes");
        Files.createDirectories(outDir);

        Process p = new ProcessBuilder(
                        System.getenv("OLIVIADB_CLI"),
                        "codegen",
                        schema.toString(),
                        "--lang",
                        "java",
                        "--profile",
                        "sdk",
                        "--package",
                        "com.oliviadb.gen.springtest",
                        "--spring",
                        "--out",
                        srcDir.toString())
                .redirectErrorStream(true)
                .start();
        String output = new String(p.getInputStream().readAllBytes());
        assertThat(p.waitFor()).as("oliviadb codegen --spring: %s", output).isZero();

        List<File> javaFiles;
        try (Stream<java.nio.file.Path> walk = Files.walk(srcDir)) {
            javaFiles = walk.filter(f -> f.toString().endsWith(".java"))
                    .map(java.nio.file.Path::toFile)
                    .toList();
        }
        assertThat(javaFiles)
                .extracting(File::getName)
                .contains("ShelfRepository.java", "SdkRepositories.java", "Shelf.java", "SdkDb.java");

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertThat(compiler).isNotNull();
        try (var fm = compiler.getStandardFileManager(null, null, null)) {
            List<String> opts = List.of(
                    "-classpath", System.getProperty("java.class.path"), "-d", outDir.toString(), "--release", "17");
            boolean ok = compiler.getTask(null, fm, null, opts, null, fm.getJavaFileObjectsFromFiles(javaFiles))
                    .call();
            assertThat(ok).as("generated --spring sources must compile").isTrue();
        }

        try (URLClassLoader loader = new URLClassLoader(
                new URL[] {outDir.toUri().toURL()}, getClass().getClassLoader())) {
            Class<?> reposConfig = loader.loadClass("com.oliviadb.gen.springtest.SdkRepositories");
            Class<?> shelfRepoType = loader.loadClass("com.oliviadb.gen.springtest.ShelfRepository");
            Class<?> shelfType = loader.loadClass("com.oliviadb.gen.springtest.Shelf");

            ClassLoader prev = Thread.currentThread().getContextClassLoader();
            Thread.currentThread().setContextClassLoader(loader);
            try {
                new ApplicationContextRunner()
                        .withClassLoader(loader)
                        .withConfiguration(AutoConfigurations.of(OliviaDbClientAutoConfiguration.class))
                        .withUserConfiguration(reposConfig)
                        .withInitializer(ctx -> {
                            var beanDef = new org.springframework.beans.factory.support.RootBeanDefinition(
                                    AggregateRepositoryFactoryBean.class);
                            beanDef.getConstructorArgumentValues().addGenericArgumentValue(shelfRepoType);
                            ((org.springframework.beans.factory.support.BeanDefinitionRegistry) ctx.getBeanFactory())
                                    .registerBeanDefinition("shelfRepository", beanDef);
                        })
                        .withPropertyValues(
                                "oliviadb.client.url=" + System.getenv("OLIVIADB_SERVER_URL"),
                                "oliviadb.client.api-key=" + System.getenv("OLIVIADB_API_KEY"),
                                "oliviadb.client.ca-file=" + System.getenv().getOrDefault("OLIVIADB_CA_FILE", ""),
                                "oliviadb.client.db-class=com.oliviadb.gen.springtest.SdkDb")
                        .run(ctx -> {
                            assertThat(ctx).hasNotFailed();
                            Object repo = ctx.getBean(shelfRepoType);
                            String pfx = "cg" + UUID.randomUUID().toString().substring(0, 6);
                            String lbl = "lbl-" + pfx;
                            var ctor = shelfType.getConstructor(
                                    String.class, String.class, int.class, Children.class, Children.class);
                            Object s1 = ctor.newInstance(pfx + "1", lbl, 7, Children.notRead(), Children.notRead());
                            Object s2 = ctor.newInstance(pfx + "2", lbl, 8, Children.notRead(), Children.notRead());
                            var save = shelfRepoType.getMethod("save", Object.class);
                            var findByStart = shelfRepoType.getMethod("findByIdStartingWith", String.class);
                            var findByLabel = shelfRepoType.getMethod("findByLabel", String.class);
                            var deleteById = shelfRepoType.getMethod("deleteById", Object.class);
                            save.invoke(repo, s1);
                            save.invoke(repo, s2);
                            try {
                                @SuppressWarnings("unchecked")
                                List<Object> byPrefix = (List<Object>) findByStart.invoke(repo, pfx);
                                assertThat(byPrefix).hasSize(2);
                                @SuppressWarnings("unchecked")
                                List<Object> byLabel = (List<Object>) findByLabel.invoke(repo, lbl);
                                assertThat(byLabel).hasSize(2);
                            } finally {
                                deleteById.invoke(repo, pfx + "1");
                                deleteById.invoke(repo, pfx + "2");
                            }
                        });
            } finally {
                Thread.currentThread().setContextClassLoader(prev);
            }
        }
    }
}
