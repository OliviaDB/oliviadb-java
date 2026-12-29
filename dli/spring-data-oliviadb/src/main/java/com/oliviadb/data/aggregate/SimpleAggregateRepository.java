// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import com.oliviadb.client.OliviaDbException;
import com.oliviadb.client.dsl.Written;
import com.oliviadb.spring.client.AggregateTemplate;
import com.oliviadb.spring.client.AggregateTransactionManager;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.auditing.DateTimeProvider;
import org.springframework.data.domain.AuditorAware;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.SliceImpl;
import org.springframework.data.domain.Sort;
import org.springframework.data.domain.Window;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.Assert;

/** Root CRUD (save inserts what carries no state signal, upsert overwrites), optimistic locking, auditing, and scrolling over generated paths and key order. */
public class SimpleAggregateRepository<M, ID> implements AggregateRepository<M, ID> {
    private final AggregateMapping<M, ID> mapping;
    private final AggregateTemplate<?> template;
    private final AggregateTransactionManager manager;
    private final AuditorAware<?> auditorAware;
    private final DateTimeProvider dateTimeProvider;

    /** Creates an aggregate repository backed by {@code mapping}, {@code template}, and {@code manager} without auditing hooks. */
    public SimpleAggregateRepository(
            AggregateMapping<M, ID> mapping, AggregateTemplate<?> template, AggregateTransactionManager manager) {
        this(mapping, template, manager, null, null);
    }

    /** Creates an aggregate repository with optional Spring Data auditing ({@code auditorAware}) and clock ({@code clock}). */
    public SimpleAggregateRepository(
            AggregateMapping<M, ID> mapping,
            AggregateTemplate<?> template,
            AggregateTransactionManager manager,
            AuditorAware<?> auditorAware,
            DateTimeProvider dateTimeProvider) {
        this.mapping = mapping;
        this.template = template;
        this.manager = manager;
        this.auditorAware = auditorAware;
        this.dateTimeProvider = dateTimeProvider;
    }

    @Override
    public <S extends M> S save(S entity) {
        return store(entity, false);
    }

    @Override
    public <S extends M> List<S> saveAll(Iterable<S> entities) {
        return storeAll(entities, false);
    }

    @Override
    public <S extends M> S upsert(S entity) {
        return store(entity, true);
    }

    @Override
    public <S extends M> List<S> upsertAll(Iterable<S> entities) {
        return storeAll(entities, true);
    }

    @SuppressWarnings("unchecked")
    final <S extends M> S applyAuditing(S entity) {
        return (S) mapping.metadata.applyAuditing(entity, auditorAware, dateTimeProvider);
    }

    @SuppressWarnings("unchecked")
    final <S extends M> S withCommittedVersion(S audited, Optional<Written> committed) {
        if (committed.isPresent() && mapping.metadata.hasVersion()) {
            return (S) mapping.metadata.withVersion(audited, committed.get().version());
        }
        return audited;
    }

    @SuppressWarnings("unchecked")
    final <S extends M> List<S> withCommittedVersion(List<S> audited, Optional<Written> committed) {
        if (committed.isPresent() && mapping.metadata.hasVersion()) {
            long version = committed.get().version();
            return audited.stream()
                    .map(e -> (S) mapping.metadata.withVersion(e, version))
                    .toList();
        }
        return audited;
    }

    private <S extends M> S store(S entity, boolean upsert) {
        Assert.notNull(entity, "entity must not be null");
        S audited = applyAuditing(entity);
        Optional<Written> committed = write(() -> persist(audited, upsert), audited, upsert);
        return withCommittedVersion(audited, committed);
    }

    private <S extends M> List<S> storeAll(Iterable<S> entities, boolean upsert) {
        List<S> input = copy(entities);
        List<S> audited = new ArrayList<>(input.size());
        for (S entity : input) {
            audited.add(applyAuditing(entity));
        }
        Optional<Written> committed = write(
                () -> audited.forEach(e -> persist(e, upsert)), audited.isEmpty() ? null : audited.get(0), upsert);
        return withCommittedVersion(audited, committed);
    }

    /**
     * Spring Data Commons, "Entity State Detection Strategies" (Persistable#isNew, then a
     * {@code @Version} property that is null, or 0 when primitive): a new entity is inserted and
     * fails on an existing key (like JPA persist); any other entity is written as an update of
     * the stored node. An entity that carries neither signal (a generated record has no
     * version component) cannot be told from a stored one, so {@code save} inserts it and an
     * existing key is a {@code DuplicateKeyException}, never a silent overwrite
     * (OliviaDB/oliviadb#250); {@link #upsert} writes it over what is stored.
     */
    private void persist(M entity, boolean upsert) {
        if (!upsert && insertsAsNew(entity)) {
            mapping.insert.accept(template, entity);
            return;
        }
        condition(entity);
        mapping.put.accept(template, entity);
    }

    private boolean insertsAsNew(M entity) {
        if (entity instanceof org.springframework.data.domain.Persistable<?> p) {
            return p.isNew();
        }
        if (mapping.metadata.hasVersion() || mapping.readVersionConfigured) {
            return mapping.version.apply(entity) == null;
        }
        return true;
    }

    private boolean hasNewStateSignal(M entity) {
        return entity instanceof org.springframework.data.domain.Persistable<?>
                || mapping.metadata.hasVersion()
                || mapping.readVersionConfigured;
    }

    @Override
    public Optional<M> findById(ID id) {
        Assert.notNull(id, "id must not be null");
        return mapping.find.apply(template, id);
    }

    /** The most paths of one {@code batchGet} (spec {@code native-protocol.md} 4.4). */
    private static final int BATCH_GET_LIMIT = 100;

    @Override
    public Optional<M> findById(ID id, Fetch fetch) {
        Assert.notNull(id, "id must not be null");
        Assert.notNull(fetch, "fetch must not be null");
        if (!fetch.isTree()) {
            return findById(id);
        }
        if (mapping.treeGet == null) {
            throw new UnsupportedOperationException(mapping.modelType.getSimpleName()
                    + ": a tree fetch needs the mapping's withTree(...) (the profile's tree read);"
                    + " this mapping was bound without it");
        }
        var request = mapping.treeGet.apply(template.db(), id);
        request = fetch.each() > 0 ? request.each(fetch.each()) : request.tree();
        try {
            var read = request.sendVersioned();
            return Optional.of(mapping.applyVersion(read.model(), read.version()));
        } catch (OliviaDbException failure) {
            if (failure.status() == 404) {
                return Optional.empty();
            }
            throw failure;
        }
    }

    @Override
    public boolean existsById(ID id) {
        return findById(id).isPresent();
    }

    @Override
    public List<M> findAllById(Iterable<ID> ids) {
        var all = copy(ids);
        var found = new ArrayList<M>();
        if (mapping.metadata.hasVersion() || mapping.readVersionConfigured) {
            // a batch item carries no version, and the entity's version component needs it
            all.forEach(id -> findById(id).ifPresent(found::add));
            return found;
        }
        for (int from = 0; from < all.size(); from += BATCH_GET_LIMIT) {
            var chunk = all.subList(from, Math.min(all.size(), from + BATCH_GET_LIMIT));
            for (var item : mapping.findMany.apply(template, chunk).items()) {
                if (item.ok()) {
                    found.add(item.node());
                } else if (item.error().status() != 404) {
                    throw item.error();
                }
            }
        }
        return found;
    }

    @Override
    public void deleteById(ID id) {
        Assert.notNull(id, "id must not be null");
        write(() -> mapping.delete.accept(template, id));
    }

    @Override
    public void delete(M entity) {
        write(() -> deleteEntity(entity));
    }

    @Override
    public void deleteAllById(Iterable<? extends ID> ids) {
        var all = copy(ids);
        write(() -> all.forEach(id -> mapping.delete.accept(template, id)));
    }

    @Override
    public void deleteAll(Iterable<? extends M> entities) {
        var all = copy(entities);
        write(() -> all.forEach(this::deleteEntity));
    }

    @Override
    public void deleteAll() {
        write(() -> {
            try (Stream<M> roots = streamAll()) {
                roots.forEach(this::deleteEntity);
            }
        });
    }

    private void deleteEntity(M entity) {
        mapping.delete.accept(template, condition(entity));
    }

    private ID condition(M entity) {
        Assert.notNull(entity, "entity must not be null");
        ID id = mapping.id.apply(entity);
        Assert.notNull(id, "entity id must not be null");
        Long version = mapping.version.apply(entity);
        if (version != null) {
            // The whole aggregate, so a child posted since the read refuses a save or a delete of the
            // root (OliviaDB/oliviadb#250).
            template.unchangedSinceAggregate(mapping.path.apply(id), version);
        }
        return id;
    }

    final Optional<Written> write(Runnable work) {
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && AggregateTransactionManager.current(template.db()) == null) {
            throw new IllegalStateException("aggregate repository writes require the aggregateTransactionManager");
        }
        return manager.executeAndReturnCommit(work);
    }

    /** A {@code save} of an entity with no new-state signal that meets an existing key says what to do. */
    private Optional<Written> write(Runnable work, M sample, boolean upsert) {
        try {
            return write(work);
        } catch (DuplicateKeyException e) {
            // A unique index refused another node's key: that the node exists is not the matter.
            if (e instanceof com.oliviadb.spring.client.DuplicateIndexKeyException
                    || upsert
                    || sample == null
                    || hasNewStateSignal(sample)
                    || mapping.listUnder != null) {
                throw e;
            }
            throw new DuplicateKeyException(
                    mapping.modelType.getSimpleName()
                            + " has no @Version component and is not Persistable, so save inserts it, and the key"
                            + " exists; use upsert to write it over the stored node, or add a @Version component"
                            + " to update with a check (" + e.getMessage() + ")",
                    e);
        }
    }

    static <T> List<T> copy(Iterable<? extends T> values) {
        Assert.notNull(values, "values must not be null");
        var copy = new ArrayList<T>();
        for (T value : values) {
            Assert.notNull(value, "values must not contain null");
            copy.add(value);
        }
        return copy;
    }

    @Override
    public long count() {
        // the server's count of the listing (native-protocol.md 4.6): no node is decoded
        return mapping.list.apply(template).count();
    }

    @Override
    public List<M> findAll() {
        try (Stream<M> roots = streamAll()) {
            return roots.toList();
        }
    }

    @Override
    public List<M> findAll(Sort sort) {
        checkSort(sort);
        return findAll();
    }

    @Override
    public Page<M> findAll(Pageable pageable) {
        Assert.notNull(pageable, "pageable must not be null");
        checkSort(pageable.getSort());
        if (pageable.isUnpaged()) {
            return new PageImpl<>(findAll());
        }
        // The window is read from the start of the listing and stops when it is full; the total is the
        // server's count, read separately (the two are not one snapshot, as with any count query).
        List<M> content;
        try (Stream<M> roots = streamAll()) {
            content = roots.skip(pageable.getOffset())
                    .limit(pageable.getPageSize())
                    .toList();
        }
        long total = count();
        return new PageImpl<>(content, pageable, total);
    }

    @Override
    public Slice<M> findSlice(Pageable pageable) {
        Assert.notNull(pageable, "pageable must not be null");
        checkSort(pageable.getSort());
        if (pageable.isUnpaged()) {
            return new SliceImpl<>(findAll());
        }
        try (Stream<M> roots = streamAll()) {
            Iterator<M> next = roots.skip(pageable.getOffset()).iterator();
            var content = new ArrayList<M>();
            while (content.size() < pageable.getPageSize() && next.hasNext()) {
                content.add(next.next());
            }
            return new SliceImpl<>(content, pageable, next.hasNext());
        }
    }

    @Override
    public Window<M> findAll(ScrollPosition position, Limit limit) {
        int pageSize = AggregateScrollSupport.resolveLimit(limit, mapping.maxPageSize);
        return AggregateScrollSupport.scrollListing(mapping, mapping.list.apply(template), position, pageSize, null);
    }

    private void checkSort(Sort sort) {
        Assert.notNull(sort, "sort must not be null");
        for (Sort.Order order : sort) {
            if (!mapping.keyProperty.equals(order.getProperty())
                    || !order.isAscending()
                    || order.isIgnoreCase()
                    || order.getNullHandling() != Sort.NullHandling.NATIVE) {
                throw new IllegalArgumentException("aggregate sort supports only ascending " + mapping.keyProperty
                        + " in database key order, not " + order);
            }
        }
    }

    @Override
    public Stream<M> streamAll() {
        return mapping.streamVersioned(mapping.list.apply(template));
    }

    @Override
    public com.oliviadb.client.dsl.Page<M> findAllAfter(@Nullable String cursor, int limit) {
        return page(cursor, limit, null);
    }

    @Override
    public com.oliviadb.client.dsl.Page<M> findAllAfter(@Nullable String cursor, int limit, long version) {
        return page(cursor, limit, version);
    }

    private com.oliviadb.client.dsl.Page<M> page(String cursor, int limit, Long version) {
        var request = mapping.list.apply(template).limit(limit);
        if (cursor != null) {
            request.afterNext(cursor);
        }
        if (version != null) {
            request.asOf(version);
        }
        return mapping.applyVersion(request.send());
    }
}
