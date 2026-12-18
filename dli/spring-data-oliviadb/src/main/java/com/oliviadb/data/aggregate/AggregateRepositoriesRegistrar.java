// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import java.lang.annotation.Annotation;
import java.util.Collection;
import java.util.List;
import org.springframework.data.repository.config.RepositoryBeanDefinitionRegistrarSupport;
import org.springframework.data.repository.config.RepositoryConfigurationExtension;
import org.springframework.data.repository.config.RepositoryConfigurationExtensionSupport;
import org.springframework.data.repository.core.RepositoryMetadata;

/** Spring Data repository registration for typed aggregates, separate from DL/I repositories. */
public class AggregateRepositoriesRegistrar extends RepositoryBeanDefinitionRegistrarSupport {
    @Override
    protected Class<? extends Annotation> getAnnotation() {
        return EnableAggregateRepositories.class;
    }

    @Override
    protected RepositoryConfigurationExtension getExtension() {
        return new RepositoryConfigurationExtensionSupport() {
            @Override
            public String getModuleName() {
                return "OliviaDB typed aggregates";
            }

            @Override
            protected String getModulePrefix() {
                return "oliviadb-aggregate";
            }

            @Override
            public String getRepositoryFactoryBeanClassName() {
                return AggregateRepositoryFactoryBean.class.getName();
            }

            @Override
            protected Collection<Class<?>> getIdentifyingTypes() {
                return List.of(AggregateRepository.class, ChildRepository.class);
            }

            @Override
            protected boolean useRepositoryConfiguration(RepositoryMetadata metadata) {
                return AggregateRepository.class.isAssignableFrom(metadata.getRepositoryInterface())
                        || ChildRepository.class.isAssignableFrom(metadata.getRepositoryInterface());
            }
        };
    }
}
