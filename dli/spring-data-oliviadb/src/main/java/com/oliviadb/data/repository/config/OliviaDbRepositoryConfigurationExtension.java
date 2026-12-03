// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.repository.config;

import com.oliviadb.data.repository.OliviaDbRepository;
import com.oliviadb.data.repository.support.OliviaDbRepositoryFactoryBean;
import com.oliviadb.dli.mapping.Segment;
import java.lang.annotation.Annotation;
import java.util.Collection;
import java.util.List;
import org.springframework.data.repository.config.RepositoryConfigurationExtensionSupport;

/** Spring Data's repository configuration for OliviaDB: repositories of {@code @Segment} types or extending {@link OliviaDbRepository}. */
public class OliviaDbRepositoryConfigurationExtension extends RepositoryConfigurationExtensionSupport {
    @Override
    public String getModuleName() {
        return "OliviaDB";
    }

    @Override
    protected String getModulePrefix() {
        return "oliviadb";
    }

    @Override
    public String getRepositoryFactoryBeanClassName() {
        return OliviaDbRepositoryFactoryBean.class.getName();
    }

    @Override
    protected Collection<Class<? extends Annotation>> getIdentifyingAnnotations() {
        return List.of(Segment.class);
    }

    @Override
    protected Collection<Class<?>> getIdentifyingTypes() {
        return List.of(OliviaDbRepository.class);
    }
}
