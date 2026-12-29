// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.repository.support;

import com.oliviadb.data.OliviaDbTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.core.support.RepositoryFactorySupport;
import org.springframework.data.repository.core.support.TransactionalRepositoryFactoryBeanSupport;

/** The factory bean of an OliviaDB repository: transactional, DL/I exceptions translated. */
public class OliviaDbRepositoryFactoryBean<T extends Repository<S, ID>, S, ID>
        extends TransactionalRepositoryFactoryBeanSupport<T, S, ID> {
    private OliviaDbTemplate template;

    /** Creates a Spring Data factory bean for {@code repositoryInterface}. */
    public OliviaDbRepositoryFactoryBean(Class<? extends T> repositoryInterface) {
        super(repositoryInterface);
    }

    /** Injects the {@link OliviaDbTemplate} and registers its mapping context. */
    @Autowired
    public void setOliviaDbTemplate(OliviaDbTemplate template) {
        this.template = template;
        setMappingContext(template.getMappingContext());
    }

    @Override
    protected RepositoryFactorySupport doCreateRepositoryFactory() {
        return new OliviaDbRepositoryFactory(template);
    }
}
