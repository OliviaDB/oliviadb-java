// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import java.lang.reflect.Method;
import java.util.Arrays;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.EnvironmentAware;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.util.ClassUtils;
import org.springframework.util.StringUtils;

/**
 * Registers the {@code <Schema>Repositories} configuration that {@code oliviadb codegen --spring}
 * wrote next to the generated {@code Db} class, so the application needs no {@code @Import} of it
 * (OliviaDB/oliviadb#260, #327). The generated package is the package of
 * {@code oliviadb.client.db-class}; a configuration class there that declares a bean method
 * returning {@link AggregateMapping} is registered, unless the context already holds that class
 * (component scanning, an {@code @Import}), so nothing is registered twice.
 * {@code oliviadb.client.aggregate-mappings=off} turns it off.
 */
final class GeneratedMappingsRegistrar implements ImportBeanDefinitionRegistrar, EnvironmentAware {
    private static final Log LOG = LogFactory.getLog(GeneratedMappingsRegistrar.class);
    private Environment env;

    @Override
    public void setEnvironment(Environment environment) {
        this.env = environment;
    }

    @Override
    public void registerBeanDefinitions(AnnotationMetadata importing, BeanDefinitionRegistry registry) {
        Binder binder = Binder.get(env);
        if ("off"
                .equalsIgnoreCase(binder.bind("oliviadb.client.aggregate-mappings", String.class)
                        .orElse("auto"))) {
            return;
        }
        String dbClass = binder.bind("oliviadb.client.db-class", String.class).orElse(null);
        if (!StringUtils.hasText(dbClass)) {
            return;
        }
        String pkg = ClassUtils.getPackageName(dbClass);
        var scanner = new ClassPathScanningCandidateComponentProvider(false, env);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Configuration.class));
        for (BeanDefinition candidate : scanner.findCandidateComponents(pkg)) {
            // Only the generated package itself, not the packages below it.
            if (!pkg.equals(ClassUtils.getPackageName(candidate.getBeanClassName()))) {
                continue;
            }
            Class<?> type;
            try {
                type = ClassUtils.forName(candidate.getBeanClassName(), ClassUtils.getDefaultClassLoader());
            } catch (ClassNotFoundException | LinkageError e) {
                LOG.warn("not registering " + candidate.getBeanClassName() + ": " + e);
                continue;
            }
            if (!declaresMapping(type) || alreadyRegistered(registry, type)) {
                continue;
            }
            registry.registerBeanDefinition(type.getName(), new RootBeanDefinition(type));
        }
    }

    private static boolean declaresMapping(Class<?> type) {
        return Arrays.stream(type.getDeclaredMethods())
                .map(Method::getReturnType)
                .anyMatch(AggregateMapping.class::isAssignableFrom);
    }

    private static boolean alreadyRegistered(BeanDefinitionRegistry registry, Class<?> type) {
        for (String name : registry.getBeanDefinitionNames()) {
            BeanDefinition d = registry.getBeanDefinition(name);
            if (type.getName().equals(d.getBeanClassName())) {
                return true;
            }
        }
        return false;
    }
}
