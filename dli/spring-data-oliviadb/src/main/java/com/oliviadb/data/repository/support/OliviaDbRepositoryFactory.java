// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.repository.support;

import com.oliviadb.data.OliviaDbTemplate;
import com.oliviadb.data.mapping.OliviaDbPersistentEntity;
import com.oliviadb.data.repository.query.OliviaDbQueryMethod;
import com.oliviadb.data.repository.query.PartTreeOliviaDbQuery;
import java.util.Optional;
import org.springframework.data.repository.core.EntityInformation;
import org.springframework.data.repository.core.RepositoryInformation;
import org.springframework.data.repository.core.RepositoryMetadata;
import org.springframework.data.repository.core.support.PersistentEntityInformation;
import org.springframework.data.repository.core.support.RepositoryFactorySupport;
import org.springframework.data.repository.query.QueryLookupStrategy;
import org.springframework.data.repository.query.ValueExpressionDelegate;

/**
 * Creates OliviaDB repositories: the domain type's aggregate is registered with the generated
 * program, CRUD methods go to {@link SimpleOliviaDbRepository}, query methods are derived from
 * their names ({@link PartTreeOliviaDbQuery}) and checked when the repository is created.
 */
public class OliviaDbRepositoryFactory extends RepositoryFactorySupport {
    private final OliviaDbTemplate template;

    /** Creates a Spring Data repository factory backed by {@code template}. */
    public OliviaDbRepositoryFactory(OliviaDbTemplate template) {
        this.template = template;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T, ID> EntityInformation<T, ID> getEntityInformation(Class<T> type) {
        OliviaDbPersistentEntity<T> e =
                (OliviaDbPersistentEntity<T>) template.getMappingContext().getRequiredPersistentEntity(type);
        return new PersistentEntityInformation<>(e);
    }

    /** Returns Spring Data {@link EntityInformation} for the domain type of {@code metadata}. */
    // Spring Data 4 calls it; Spring Data 3 has no such method (the Boot 3 build of these sources), so no @Override.
    public EntityInformation<?, ?> getEntityInformation(RepositoryMetadata metadata) {
        return getEntityInformation(metadata.getDomainType());
    }

    @Override
    protected Object getTargetRepository(RepositoryInformation info) {
        template.register(info.getDomainType());
        return getTargetRepositoryViaReflection(info, getEntityInformation(info.getDomainType()), template);
    }

    @Override
    protected Class<?> getRepositoryBaseClass(RepositoryMetadata metadata) {
        return SimpleOliviaDbRepository.class;
    }

    @Override
    protected Optional<QueryLookupStrategy> getQueryLookupStrategy(
            QueryLookupStrategy.Key key, ValueExpressionDelegate delegate) {
        return Optional.of((method, metadata, factory, named) ->
                new PartTreeOliviaDbQuery(new OliviaDbQueryMethod(method, metadata, factory), template, factory));
    }
}
