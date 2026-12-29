// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import com.oliviadb.client.dsl.Db;
import com.oliviadb.spring.repository.DliCrudRepository;
import com.oliviadb.spring.repository.DliRepositoryFactoryBean;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.aot.generate.GeneratedFiles.Kind;
import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.beans.factory.aot.BeanFactoryInitializationAotContribution;
import org.springframework.beans.factory.aot.BeanFactoryInitializationAotProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfigurationPackages;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.ResolvableType;
import org.springframework.core.env.Environment;
import org.springframework.util.ClassUtils;

/**
 * What a native image needs that Spring's own processing does not see: the model's classes (found by a class path scan,
 * which a native image cannot run, so their names are written into a resource), the classes of the package of {@code
 * oliviadb.client.db-class}, and the interfaces of the DL/I repositories, which are JDK proxies.
 */
class OliviaDbAotProcessor implements BeanFactoryInitializationAotProcessor {
    static final String MODEL_CLASSES = "META-INF/oliviadb/model-classes";

    @Override
    public BeanFactoryInitializationAotContribution processAheadOfTime(ConfigurableListableBeanFactory beans) {
        Environment env = beans.getBean(Environment.class);
        List<Class<?>> model = new ArrayList<>();
        Set<Class<?>> reflected = new LinkedHashSet<>();
        Set<Class<?>> proxies = new LinkedHashSet<>();
        if (env.getProperty("oliviadb.model.schema") != null) {
            List<String> packages = Binder.get(env)
                    .bind("oliviadb.model.packages", Bindable.listOf(String.class))
                    .orElse(List.of());
            model.addAll(Arrays.asList(OliviaDbModelAutoConfiguration.modelClasses(
                    packages.isEmpty() ? AutoConfigurationPackages.get(beans) : packages)));
            model.forEach(c -> reach(c, reflected));
        }
        // The starter makes its Db bean by reflection, the class of db-class or Db itself.
        if (beans.getBeanNamesForType(Db.class, true, false).length > 0) {
            reflected.add(Db.class);
        }
        String db = env.getProperty("oliviadb.client.db-class");
        if (db != null && !db.isBlank()) {
            generated(ClassUtils.getPackageName(db.trim()), reflected);
        }
        for (String name : beans.getBeanNamesForType(DliRepositoryFactoryBean.class, true, false)) {
            var definition = beans.getBeanDefinition(name.startsWith("&") ? name.substring(1) : name);
            var values = definition.getConstructorArgumentValues().getIndexedArgumentValues();
            var generic = definition.getConstructorArgumentValues().getGenericArgumentValues();
            Object value = !generic.isEmpty()
                    ? generic.get(0).getValue()
                    : values.isEmpty()
                            ? null
                            : values.values().iterator().next().getValue();
            if (value != null) {
                Class<?> repository = value instanceof Class<?> c
                        ? c
                        : ClassUtils.resolveClassName(value.toString(), beans.getBeanClassLoader());
                proxies.add(repository);
                reach(
                        ResolvableType.forClass(repository)
                                .as(DliCrudRepository.class)
                                .getGeneric(0)
                                .resolve(),
                        reflected);
            }
        }
        if (reflected.isEmpty() && proxies.isEmpty()) {
            return null;
        }
        return (context, code) -> {
            hints(context.getRuntimeHints(), reflected, proxies);
            if (!model.isEmpty()) {
                StringBuilder names = new StringBuilder();
                model.forEach(c -> names.append(c.getName()).append('\n'));
                context.getGeneratedFiles().addFile(Kind.RESOURCE, MODEL_CLASSES, names.toString());
                context.getRuntimeHints().resources().registerPattern(MODEL_CLASSES);
            }
        };
    }

    @SuppressWarnings("deprecation") // DECLARED_FIELDS: the name Spring 6.2 (the Boot 3 starter) has
    private static void hints(RuntimeHints hints, Set<Class<?>> reflected, Set<Class<?>> proxies) {
        for (Class<?> c : reflected) {
            hints.reflection()
                    .registerType(
                            c,
                            MemberCategory.DECLARED_FIELDS,
                            MemberCategory.INVOKE_DECLARED_CONSTRUCTORS,
                            MemberCategory.INVOKE_DECLARED_METHODS);
        }
        for (Class<?> p : proxies) {
            hints.proxies().registerJdkProxy(p);
            hints.reflection().registerType(p, MemberCategory.INVOKE_DECLARED_METHODS);
            hints.reflection()
                    .registerType(
                            com.oliviadb.spring.repository.SimpleDliRepository.class,
                            MemberCategory.INVOKE_PUBLIC_METHODS);
        }
    }

    /** The model classes an ahead-of-time build named, or null when it named none. */
    static Class<?>[] indexed(ClassLoader loader) {
        try (InputStream in = loader.getResourceAsStream(MODEL_CLASSES)) {
            if (in == null) {
                return null;
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .lines()
                    .map(name -> ClassUtils.resolveClassName(name, loader))
                    .toArray(Class<?>[]::new);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Every class of the generated package: the records and enums the {@code Db} reads by reflection. */
    private static void generated(String pkg, Set<Class<?>> reflected) {
        var scan = new ClassPathScanningCandidateComponentProvider(false) {
            @Override
            protected boolean isCandidateComponent(
                    org.springframework.beans.factory.annotation.AnnotatedBeanDefinition definition) {
                return true;
            }
        };
        scan.addIncludeFilter((reader, factory) -> true);
        for (var definition : scan.findCandidateComponents(pkg)) {
            reflected.add(ClassUtils.resolveClassName(definition.getBeanClassName(), null));
        }
    }

    /** {@code c}, its superclasses and the application's types its fields and record components hold. */
    private static void reach(Class<?> c, Set<Class<?>> reflected) {
        if (c == null
                || c.isPrimitive()
                || c.isArray()
                || c.getName().startsWith("java.")
                || c.getName().startsWith("javax.")
                || c.getName().startsWith("com.oliviadb.client.")
                || !reflected.add(c)) {
            return;
        }
        reach(c.getSuperclass(), reflected);
        for (var f : c.getDeclaredFields()) {
            reach(f.getGenericType(), reflected);
        }
        if (c.isRecord()) {
            for (RecordComponent component : c.getRecordComponents()) {
                reach(component.getGenericType(), reflected);
            }
        }
    }

    private static void reach(Type type, Set<Class<?>> reflected) {
        if (type instanceof Class<?> c) {
            reach(c, reflected);
        } else if (type instanceof ParameterizedType p) {
            reach(p.getRawType(), reflected);
            for (Type argument : p.getActualTypeArguments()) {
                reach(argument, reflected);
            }
        }
    }
}
