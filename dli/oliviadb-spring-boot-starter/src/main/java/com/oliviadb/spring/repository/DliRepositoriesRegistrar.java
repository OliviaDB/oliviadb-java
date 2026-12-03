// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.repository;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.util.ClassUtils;

/** Registers a {@link DliRepositoryFactoryBean} for each {@link DliRepository} interface found. */
public class DliRepositoriesRegistrar implements ImportBeanDefinitionRegistrar {
    @Override
    public void registerBeanDefinitions(AnnotationMetadata meta, BeanDefinitionRegistry registry) {
        Map<String, Object> a = meta.getAnnotationAttributes(EnableDliRepositories.class.getName());
        List<String> pkgs = new ArrayList<>(List.of((String[]) a.get("basePackages")));
        if (pkgs.isEmpty()) {
            pkgs.add(ClassUtils.getPackageName(meta.getClassName()));
        }
        var scan = new ClassPathScanningCandidateComponentProvider(false) {
            @Override
            protected boolean isCandidateComponent(AnnotatedBeanDefinition d) {
                return d.getMetadata().isInterface();
            }
        };
        scan.addIncludeFilter(new AnnotationTypeFilter(DliRepository.class));
        for (String pkg : pkgs) {
            for (BeanDefinition d : scan.findCandidateComponents(pkg)) {
                String cls = d.getBeanClassName();
                var b = BeanDefinitionBuilder.genericBeanDefinition(DliRepositoryFactoryBean.class)
                        .addConstructorArgValue(cls);
                registry.registerBeanDefinition(
                        ClassUtils.getShortNameAsProperty(ClassUtils.resolveClassName(cls, null)),
                        b.getBeanDefinition());
            }
        }
    }
}
