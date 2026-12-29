// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.repository.support;

import com.oliviadb.data.OliviaDbQuery;
import com.oliviadb.data.OliviaDbTemplate;
import com.oliviadb.data.repository.OliviaDbRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.repository.core.EntityInformation;
import org.springframework.data.support.PageableExecutionUtils;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The implementation behind every {@link OliviaDbRepository}: reads in read-only transactions
 * (PROCOPT=G unless a read-write transaction is already active), writes in read-write ones.
 */
@Transactional(readOnly = true)
public class SimpleOliviaDbRepository<T, ID> implements OliviaDbRepository<T, ID> {
    private final EntityInformation<T, ID> info;
    private final OliviaDbTemplate t;
    private final Class<T> type;
    private final String idName;

    /** Creates the default Spring Data repository implementation for entity {@code info} over {@code t}. */
    public SimpleOliviaDbRepository(EntityInformation<T, ID> info, OliviaDbTemplate t) {
        this.info = info;
        this.t = t;
        this.type = info.getJavaType();
        var id = t.getMappingContext().getRequiredPersistentEntity(type).getIdProperty();
        this.idName = id == null ? null : id.getName();
    }

    @Override
    @Transactional
    public <S extends T> S save(S aggregate) {
        return t.save(aggregate);
    }

    @Override
    @Transactional
    public <S extends T> List<S> saveAll(Iterable<S> aggregates) {
        List<S> out = new ArrayList<>();
        for (S s : aggregates) {
            out.add(t.save(s));
        }
        return out;
    }

    @Override
    @Transactional
    public <S extends T> S insert(S aggregate) {
        return t.insert(aggregate);
    }

    @Override
    public Optional<T> findById(ID id) {
        return t.findById(type, id);
    }

    @Override
    public boolean existsById(ID id) {
        return t.existsById(type, id);
    }

    @Override
    public List<T> findAll() {
        return t.list(OliviaDbQuery.of(type));
    }

    @Override
    public List<T> findAllById(Iterable<ID> ids) {
        List<T> out = new ArrayList<>();
        for (ID id : ids) {
            t.findById(type, id).ifPresent(out::add);
        }
        return out;
    }

    @Override
    public long count() {
        return t.count(OliviaDbQuery.of(type));
    }

    @Override
    @Transactional
    public void deleteById(ID id) {
        t.deleteById(type, id);
    }

    @Override
    @Transactional
    public void delete(T aggregate) {
        t.delete(aggregate);
    }

    @Override
    @Transactional
    public void deleteAllById(Iterable<? extends ID> ids) {
        for (ID id : ids) {
            t.deleteById(type, id);
        }
    }

    @Override
    @Transactional
    public void deleteAll(Iterable<? extends T> aggregates) {
        for (T a : aggregates) {
            t.delete(a);
        }
    }

    @Override
    @Transactional
    public void deleteAll() {
        List<T> all = t.list(OliviaDbQuery.of(type));
        for (T a : all) {
            t.delete(a);
        }
    }

    private void checkSort(Sort sort) {
        for (Sort.Order o : sort) {
            if (!o.getProperty().equals(idName) || !o.isAscending() || o.isIgnoreCase()) {
                throw new InvalidDataAccessApiUsageException(type.getSimpleName()
                        + ": roots come in key sequence; sorting by " + o + " is not done by the database");
            }
        }
    }

    @Override
    public List<T> findAll(Sort sort) {
        checkSort(sort);
        return findAll();
    }

    @Override
    public Page<T> findAll(Pageable p) {
        checkSort(p.getSort());
        if (p.isUnpaged()) {
            return PageableExecutionUtils.getPage(findAll(), p, this::count);
        }
        OliviaDbQuery q = OliviaDbQuery.of(type)
                .skip(p.getOffset())
                .limit(p.getPageSize())
                .continuation(List.of(type, "findAll"));
        return PageableExecutionUtils.getPage(t.list(q), p, this::count);
    }

    @Override
    @Transactional(propagation = Propagation.SUPPORTS)
    public Stream<T> streamAll() {
        return t.stream(OliviaDbQuery.of(type));
    }
}
