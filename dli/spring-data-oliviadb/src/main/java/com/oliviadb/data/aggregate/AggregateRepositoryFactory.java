// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import com.oliviadb.client.OliviaDbException;
import com.oliviadb.spring.client.AggregateExceptionTranslator;
import com.oliviadb.spring.client.AggregateTemplate;
import com.oliviadb.spring.client.AggregateTransactionManager;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.data.auditing.DateTimeProvider;
import org.springframework.data.domain.AuditorAware;
import org.springframework.data.repository.core.EntityInformation;
import org.springframework.data.repository.core.RepositoryInformation;
import org.springframework.data.repository.core.RepositoryMetadata;
import org.springframework.data.repository.core.support.AbstractEntityInformation;
import org.springframework.data.repository.core.support.RepositoryFactorySupport;
import org.springframework.data.repository.query.QueryLookupStrategy;
import org.springframework.data.repository.query.QueryMethod;
import org.springframework.data.repository.query.ValueExpressionDelegate;

/** Resolves the typed path mapping and validates indexed query methods at repository creation. */
final class AggregateRepositoryFactory extends RepositoryFactorySupport {
    private final AggregateTemplate<?> template;
    private final AggregateTransactionManager manager;
    private final AuditorAware<?> auditorAware;
    private final DateTimeProvider dateTimeProvider;
    private final Map<Class<?>, AggregateMapping<?, ?>> mappings = new LinkedHashMap<>();

    AggregateRepositoryFactory(
            AggregateTemplate<?> template,
            AggregateTransactionManager manager,
            List<AggregateMapping<?, ?>> mappings,
            AuditorAware<?> auditorAware,
            DateTimeProvider dateTimeProvider) {
        this.template = template;
        this.manager = manager;
        this.auditorAware = auditorAware;
        this.dateTimeProvider = dateTimeProvider;
        // The same Spring exception outside a transaction as at a commit (OliviaDB/oliviadb#249).
        addRepositoryProxyPostProcessor((proxy, information) -> proxy.addAdvice((MethodInterceptor) call -> {
            try {
                return call.proceed();
            } catch (OliviaDbException failure) {
                throw AggregateExceptionTranslator.translate(failure, null);
            }
        }));
        for (AggregateMapping<?, ?> mapping : mappings) {
            if (this.mappings.putIfAbsent(mapping.modelType, mapping) != null) {
                throw new IllegalArgumentException("more than one AggregateMapping for " + mapping.modelType.getName());
            }
        }
    }

    @Override
    public <M, ID> EntityInformation<M, ID> getEntityInformation(Class<M> type) {
        AggregateMapping<M, ID> mapping = mapping(type);
        return new AbstractEntityInformation<M, ID>(type) {
            @Override
            public ID getId(M entity) {
                return mapping.id.apply(entity);
            }

            @Override
            public Class<ID> getIdType() {
                return mapping.idType;
            }
        };
    }

    @Override
    protected Object getTargetRepository(RepositoryInformation information) {
        var mapping = mapping(information);
        if (ChildRepository.class.isAssignableFrom(information.getRepositoryInterface())) {
            if (mapping.listUnder == null) {
                throw new IllegalArgumentException(
                        information.getRepositoryInterface().getName()
                                + " is a ChildRepository, but the mapping of " + mapping.modelType.getName()
                                + " is not a child mapping (AggregateMapping.child)");
            }
            return new SimpleChildRepository<>(mapping, template, manager, auditorAware, dateTimeProvider);
        }
        if (mapping.listUnder != null) {
            throw new IllegalArgumentException(
                    information.getRepositoryInterface().getName()
                            + ": " + mapping.modelType.getName() + " is a child type, so its repository extends"
                            + " ChildRepository (a child is listed under its parent)");
        }
        return new SimpleAggregateRepository<>(mapping, template, manager, auditorAware, dateTimeProvider);
    }

    @Override
    protected Class<?> getRepositoryBaseClass(RepositoryMetadata metadata) {
        return ChildRepository.class.isAssignableFrom(metadata.getRepositoryInterface())
                ? SimpleChildRepository.class
                : SimpleAggregateRepository.class;
    }

    @Override
    protected Optional<QueryLookupStrategy> getQueryLookupStrategy(
            QueryLookupStrategy.Key key, ValueExpressionDelegate delegate) {
        return Optional.of((method, metadata, projections, named) -> {
            if (key == QueryLookupStrategy.Key.USE_DECLARED_QUERY
                    || named.hasQuery(metadata.getDomainType().getSimpleName() + "." + method.getName())) {
                throw new IllegalArgumentException("aggregate repository named queries are unsupported: " + method);
            }
            if (ChildRepository.class.isAssignableFrom(metadata.getRepositoryInterface())) {
                throw new UnsupportedOperationException(method + ": derived query methods of a ChildRepository are"
                        + " not supported yet (docs/spring-aggregates.md, open); use findAllByParent or the template");
            }
            return new AggregateDerivedQuery<>(
                    method, new QueryMethod(method, metadata, projections), mapping(metadata), template);
        });
    }

    @SuppressWarnings("unchecked")
    private <M, ID> AggregateMapping<M, ID> mapping(Class<M> type) {
        var mapping = mappings.get(type);
        if (mapping == null) {
            throw new IllegalArgumentException("no AggregateMapping bean for " + type.getName());
        }
        return (AggregateMapping<M, ID>) mapping;
    }

    private AggregateMapping<?, ?> mapping(RepositoryMetadata metadata) {
        var mapping = mapping(metadata.getDomainType());
        if (!mapping.idType.equals(metadata.getIdType())) {
            throw new IllegalArgumentException(metadata.getRepositoryInterface().getName() + ": repository id type "
                    + metadata.getIdType().getName() + " does not match mapping id type " + mapping.idType.getName());
        }
        return mapping;
    }
}
