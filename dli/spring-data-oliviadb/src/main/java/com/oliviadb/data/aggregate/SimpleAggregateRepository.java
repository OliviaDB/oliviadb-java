// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import com.oliviadb.client.dsl.Written;
import com.oliviadb.spring.client.AggregateTemplate;
import com.oliviadb.spring.client.AggregateTransactionManager;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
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

    public SimpleAggregateRepository(
            AggregateMapping<M, ID> mapping, AggregateTemplate<?> template, AggregateTransactionManager manager) {
        this(mapping, template, manager, null, null);
    }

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
    private <S extends M> S store(S entity, boolean upsert) {
        Assert.notNull(entity, "entity must not be null");
        S audited = (S) mapping.metadata.applyAuditing(entity, auditorAware, dateTimeProvider);
        Optional<Written> committed = write(() -> persist(audited, upsert), audited, upsert);
        if (committed.isPresent() && mapping.metadata.hasVersion()) {
            return (S) mapping.metadata.withVersion(audited, committed.get().version());
        }
        return audited;
    }

    @SuppressWarnings("unchecked")
    private <S extends M> List<S> storeAll(Iterable<S> entities, boolean upsert) {
        List<S> input = copy(entities);
        List<S> audited = new ArrayList<>(input.size());
        for (S entity : input) {
            audited.add((S) mapping.metadata.applyAuditing(entity, auditorAware, dateTimeProvider));
        }
        Optional<Written> committed = write(
                () -> audited.forEach(e -> persist(e, upsert)), audited.isEmpty() ? null : audited.get(0), upsert);
        if (committed.isPresent() && mapping.metadata.hasVersion()) {
            long version = committed.get().version();
            return audited.stream()
                    .map(e -> (S) mapping.metadata.withVersion(e, version))
                    .toList();
        }
        return audited;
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

    @Override
    public boolean existsById(ID id) {
        return findById(id).isPresent();
    }

    @Override
    public List<M> findAllById(Iterable<ID> ids) {
        var found = new ArrayList<M>();
        copy(ids).forEach(id -> findById(id).ifPresent(found::add));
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
            template.unchangedSince(mapping.path.apply(id), version);
        }
        return id;
    }

    private Optional<Written> write(Runnable work) {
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
            if (upsert || sample == null || hasNewStateSignal(sample)) {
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

    private static <T> List<T> copy(Iterable<? extends T> values) {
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
        try (Stream<M> roots = streamAll()) {
            return roots.count();
        }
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
        var content = new ArrayList<M>();
        long offset = pageable.getOffset();
        long total = 0;
        try (Stream<M> roots = streamAll()) {
            Iterator<M> it = roots.iterator();
            while (it.hasNext()) {
                M root = it.next();
                if (total >= offset && content.size() < pageable.getPageSize()) {
                    content.add(root);
                }
                total++;
            }
        }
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
    public com.oliviadb.client.dsl.Page<M> findAllAfter(String cursor, int limit) {
        return page(cursor, limit, null);
    }

    @Override
    public com.oliviadb.client.dsl.Page<M> findAllAfter(String cursor, int limit, long version) {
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
