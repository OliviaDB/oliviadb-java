// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import com.oliviadb.spring.client.AggregateTemplate;
import com.oliviadb.spring.client.AggregateTransactionManager;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.auditing.DateTimeProvider;
import org.springframework.data.domain.AuditorAware;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.core.support.RepositoryFactoryBeanSupport;
import org.springframework.data.repository.core.support.RepositoryFactorySupport;

/** Spring Data creates one factory bean for each aggregate repository interface. */
public class AggregateRepositoryFactoryBean<R extends Repository<M, ID>, M, ID>
        extends RepositoryFactoryBeanSupport<R, M, ID> {
    private AggregateRepositoryFactory factory;

    /** Creates a Spring Data factory bean for typed aggregate repository interface {@code repositoryInterface}. */
    public AggregateRepositoryFactoryBean(Class<? extends R> repositoryInterface) {
        super(repositoryInterface);
    }

    /** Injects the aggregate template, transaction manager, entity mappings, and optional auditing hooks. */
    @Autowired
    public void configure(
            AggregateTemplate<?> template,
            AggregateTransactionManager manager,
            List<AggregateMapping<?, ?>> mappings,
            ObjectProvider<AuditorAware<?>> auditorAware,
            ObjectProvider<DateTimeProvider> dateTimeProvider) {
        factory = new AggregateRepositoryFactory(
                template, manager, mappings, auditorAware.getIfAvailable(), dateTimeProvider.getIfAvailable());
    }

    @Override
    protected RepositoryFactorySupport createRepositoryFactory() {
        return factory;
    }
}
