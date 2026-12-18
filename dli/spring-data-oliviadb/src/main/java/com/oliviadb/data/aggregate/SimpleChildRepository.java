// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import com.oliviadb.spring.client.AggregateTemplate;
import com.oliviadb.spring.client.AggregateTransactionManager;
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
 * repository proxy exposes only {@link ChildRepository}'s methods); the listing is the one under a
 * parent.
 */
public class SimpleChildRepository<M, ID, P> extends SimpleAggregateRepository<M, ID>
        implements ChildRepository<M, ID, P> {
    private final AggregateMapping<M, ID> mapping;
    private final AggregateTemplate<?> template;

    public SimpleChildRepository(
            AggregateMapping<M, ID> mapping,
            AggregateTemplate<?> template,
            AggregateTransactionManager manager,
            AuditorAware<?> auditorAware,
            DateTimeProvider dateTimeProvider) {
        super(mapping, template, manager, auditorAware, dateTimeProvider);
        Assert.state(mapping.listUnder != null, mapping.modelType.getName() + ": not a child mapping");
        this.mapping = mapping;
        this.template = template;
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
