// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import com.oliviadb.client.dsl.Written;
import com.oliviadb.spring.client.AggregateTemplate;
import com.oliviadb.spring.client.AggregateTransactionManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.springframework.data.auditing.DateTimeProvider;
import org.springframework.data.domain.AuditorAware;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Window;
import org.springframework.util.Assert;

/**
 * The write, read-by-id and auditing parts are those of {@link SimpleAggregateRepository} (the
 * repository proxy exposes only {@link ChildRepository}'s methods); the listing and parent-scoped
 * insert are those under a parent.
 */
public class SimpleChildRepository<M, ID, P> extends SimpleAggregateRepository<M, ID>
        implements ChildRepository<M, ID, P> {
    private final AggregateMapping<M, ID> mapping;
    private final AggregateTemplate<?> template;

    /** Creates a child repository backed by {@code mapping}, {@code template}, {@code manager}, and optional auditing hooks. */
    public SimpleChildRepository(
            AggregateMapping<M, ID> mapping,
            AggregateTemplate<?> template,
            AggregateTransactionManager manager,
            AuditorAware<?> auditorAware,
            DateTimeProvider dateTimeProvider) {
        super(mapping, template, manager, auditorAware, dateTimeProvider);
        Assert.state(
                mapping.listUnder != null && mapping.insertUnder != null,
                mapping.modelType.getName() + ": not a child mapping");
        this.mapping = mapping;
        this.template = template;
    }

    @Override
    public <S extends M> S insert(P parent, S entity) {
        Assert.notNull(parent, "parent must not be null");
        Assert.notNull(entity, "entity must not be null");
        S audited = applyAuditing(entity);
        Optional<Written> committed = write(() -> mapping.insertUnder.accept(template, parent, audited));
        return withCommittedVersion(audited, committed);
    }

    @Override
    public <S extends M> List<S> insertAll(P parent, Iterable<S> entities) {
        Assert.notNull(parent, "parent must not be null");
        List<S> input = copy(entities);
        List<S> audited = new ArrayList<>(input.size());
        for (S entity : input) {
            audited.add(applyAuditing(entity));
        }
        Optional<Written> committed =
                write(() -> audited.forEach(e -> mapping.insertUnder.accept(template, parent, e)));
        return withCommittedVersion(audited, committed);
    }

    @Override
    public List<M> findAllByParent(P parent) {
        try (Stream<M> children = streamByParent(parent)) {
            return children.toList();
        }
    }

    @Override
    public Stream<M> streamByParent(P parent) {
        Assert.notNull(parent, "parent must not be null");
        return mapping.streamVersioned(mapping.listUnder.apply(template, parent));
    }

    @Override
    public Window<M> findAllByParent(P parent, ScrollPosition position, Limit limit) {
        Assert.notNull(parent, "parent must not be null");
        int maxPage = Math.min(1000, mapping.grantUnder.apply(parent).orElse(1000));
        int pageSize = AggregateScrollSupport.resolveLimit(limit, maxPage);
        return AggregateScrollSupport.scrollListing(
                mapping, mapping.listUnder.apply(template, parent), position, pageSize, null, maxPage);
    }

    @Override
    public Optional<M> findById(ID id) {
        return super.findById(id);
    }
}
