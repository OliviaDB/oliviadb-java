// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.EnvironmentAware;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar;
import org.springframework.core.annotation.AnnotationUtils;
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
 * (component scanning, an {@code @Import}), so nothing is registered twice, and not when a bean
 * of a name one of its {@code @Bean} methods declares exists already (the application's own
 * {@code CustomerMapping} class is the bean {@code customerMapping}): that is logged as a warning
 * and the application's beans stand (OliviaDB/oliviadb#559).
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
            List<String> clashes = clashingBeanNames(registry, type);
            if (!clashes.isEmpty()) {
                // The application has beans of the names this configuration declares (a class named
                // CustomerMapping has the bean name customerMapping): the generated mappings are not
                // registered, as the application's own win; registering would fail the start.
                LOG.warn("not registering " + type.getName() + ": the context already holds beans named " + clashes
                        + " (its own mappings stand in for the generated ones; set "
                        + "oliviadb.client.aggregate-mappings=off to silence this, or rename the beans)");
                continue;
            }
            registry.registerBeanDefinition(type.getName(), new RootBeanDefinition(type));
        }
    }

    /** The names of the {@code @Bean} methods of {@code type} that a bean definition of the registry already has. */
    private static List<String> clashingBeanNames(BeanDefinitionRegistry registry, Class<?> type) {
        List<String> out = new ArrayList<>();
        for (Method m : type.getDeclaredMethods()) {
            Bean bean = AnnotationUtils.findAnnotation(m, Bean.class);
            if (bean == null) {
                continue;
            }
            String[] names = bean.name().length > 0 ? bean.name() : bean.value();
            for (String name : names.length > 0 ? names : new String[] {m.getName()}) {
                if (registry.containsBeanDefinition(name) || registry.isAlias(name)) {
                    out.add(name);
                }
            }
        }
        return out;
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
