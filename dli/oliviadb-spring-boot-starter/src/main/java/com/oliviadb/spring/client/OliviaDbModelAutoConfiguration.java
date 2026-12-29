// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import com.oliviadb.client.NativeTransport;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.model.EntityDb;
import com.oliviadb.client.model.Repository;
import com.oliviadb.client.schema.Aggregate;
import com.oliviadb.client.schema.Child;
import com.oliviadb.client.schema.Projection;
import java.util.ArrayList;
import java.util.List;
import org.springframework.aop.support.AopUtils;
import org.springframework.aot.AotDetector;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurationPackages;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.util.ClassUtils;

/**
 * With {@code oliviadb.model.schema}: the {@link EntityDb} of the application's {@code @Aggregate}, {@code @Child} and
 * {@code @Projection} classes, over the client of {@code oliviadb.client.*}, and its {@link ModelTransactionManager}.
 * The application's repositories are its own beans that extend {@link Repository}.
 */
@AutoConfiguration(after = OliviaDbClientAutoConfiguration.class)
@ConditionalOnProperty(prefix = "oliviadb.model", name = "schema")
@EnableConfigurationProperties(OliviaDbModelProperties.class)
public class OliviaDbModelAutoConfiguration {
    /** Opens the {@link EntityDb} bean for the scanned {@code @Node} model classes. */
    @Bean
    @ConditionalOnMissingBean
    public EntityDb oliviaDbEntities(
            OliviaDbModelProperties p,
            BeanFactory beans,
            ObjectProvider<NativeTransport> nat,
            ObjectProvider<OliviaDbClient> http) {
        List<String> packages = p.getPackages().isEmpty() ? AutoConfigurationPackages.get(beans) : p.getPackages();
        // A native image cannot scan the class path: the names the ahead-of-time build wrote.
        Class<?>[] indexed = AotDetector.useGeneratedArtifacts()
                ? OliviaDbAotProcessor.indexed(ClassUtils.getDefaultClassLoader())
                : null;
        Class<?>[] classes = indexed != null ? indexed : modelClasses(packages);
        NativeTransport n = nat.getIfAvailable();
        return n != null
                ? EntityDb.open(n, p.getSchema(), p.getVersion(), classes)
                : EntityDb.open(http.getObject(), p.getSchema(), p.getVersion(), classes);
    }

    static Class<?>[] modelClasses(List<String> packages) {
        var scan = new ClassPathScanningCandidateComponentProvider(false) {
            @Override
            protected boolean isCandidateComponent(AnnotatedBeanDefinition definition) {
                return true;
            }
        };
        scan.addIncludeFilter(new AnnotationTypeFilter(Aggregate.class));
        scan.addIncludeFilter(new AnnotationTypeFilter(Child.class));
        scan.addIncludeFilter(new AnnotationTypeFilter(Projection.class));
        List<Class<?>> found = new ArrayList<>();
        for (String name : packages) {
            for (var definition : scan.findCandidateComponents(name)) {
                found.add(
                        ClassUtils.resolveClassName(definition.getBeanClassName(), ClassUtils.getDefaultClassLoader()));
            }
        }
        if (found.isEmpty()) {
            throw new IllegalStateException("oliviadb.model.schema is set and no @Aggregate class is in " + packages
                    + ": name them with oliviadb.model.packages");
        }
        return found.toArray(Class<?>[]::new);
    }

    /** Creates the {@link ModelTransactionManager} bean for {@code @Transactional} entity-model work. */
    @Bean
    @ConditionalOnMissingBean
    public ModelTransactionManager modelTransactionManager(EntityDb db) {
        return new ModelTransactionManager(db);
    }

    /**
     * A repository's methods are final, so a class proxy of it would run them on an empty copy: refused at start, with
     * what to do, rather than failing at the first read.
     */
    @Bean
    static BeanPostProcessor oliviaDbRepositoryProxies() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String name) {
                if (bean instanceof Repository<?> && AopUtils.isCglibProxy(bean)) {
                    throw new IllegalStateException("bean " + name + " is a proxied model repository: annotate it"
                            + " @Component (not @Repository) and put @Transactional on the service that uses it");
                }
                return bean;
            }
        };
    }
}
