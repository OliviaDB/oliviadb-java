// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.repository.config;

import com.oliviadb.data.repository.EnableOliviaDbRepositories;
import java.lang.annotation.Annotation;
import org.springframework.data.repository.config.RepositoryBeanDefinitionRegistrarSupport;
import org.springframework.data.repository.config.RepositoryConfigurationExtension;

/** Registers the repositories {@link EnableOliviaDbRepositories} asks for. */
public class OliviaDbRepositoriesRegistrar extends RepositoryBeanDefinitionRegistrarSupport {
    @Override
    protected Class<? extends Annotation> getAnnotation() {
        return EnableOliviaDbRepositories.class;
    }

    @Override
    protected RepositoryConfigurationExtension getExtension() {
        return new OliviaDbRepositoryConfigurationExtension();
    }
}
