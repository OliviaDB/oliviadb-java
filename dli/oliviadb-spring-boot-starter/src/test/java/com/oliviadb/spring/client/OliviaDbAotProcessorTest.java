// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.oliviadb.spring.client.modelshop.Customer;
import com.oliviadb.spring.client.modelshop.Order;
import com.oliviadb.spring.repository.DliCrudRepository;
import com.oliviadb.spring.repository.DliRepositoryFactoryBean;
import org.junit.jupiter.api.Test;
import org.springframework.aot.generate.DefaultGenerationContext;
import org.springframework.aot.generate.GeneratedFiles;
import org.springframework.aot.generate.InMemoryGeneratedFiles;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.javapoet.ClassName;
import org.springframework.mock.env.MockEnvironment;

/**
 * The ahead-of-time processing for a native image (Spring Framework reference, "Ahead of Time Optimizations"): the
 * model's classes are hinted and named in a resource, which is what a native image reads in place of the scan.
 */
class OliviaDbAotProcessorTest {
    @Test
    void theModelIsHintedAndIndexed() throws java.io.IOException, ReflectiveOperationException {
        var beans = new DefaultListableBeanFactory();
        beans.registerSingleton(
                "environment",
                new MockEnvironment()
                        .withProperty("oliviadb.model.schema", "shop")
                        .withProperty("oliviadb.model.packages", "com.oliviadb.spring.client.modelshop"));
        var files = new InMemoryGeneratedFiles();
        var context = generation(files);

        new OliviaDbAotProcessor().processAheadOfTime(beans).applyTo(context, null);
        context.writeGeneratedContent();

        var hints = context.getRuntimeHints();
        assertThat(RuntimeHintsPredicates.reflection().onType(Customer.class)).accepts(hints);
        assertThat(RuntimeHintsPredicates.reflection().onType(Order.class)).accepts(hints);
        assertThat(RuntimeHintsPredicates.resource().forResource(OliviaDbAotProcessor.MODEL_CLASSES))
                .accepts(hints);
        assertThat(files.getGeneratedFileContent(GeneratedFiles.Kind.RESOURCE, OliviaDbAotProcessor.MODEL_CLASSES))
                .contains(Customer.class.getName(), Order.class.getName());
    }

    record Holder(String id) {}

    interface Holders extends DliCrudRepository<Holder, String> {}

    /** A DL/I repository is a JDK proxy of the application's interface. */
    @Test
    void aDliRepositoryIsAHintedProxy() throws java.io.IOException, ReflectiveOperationException {
        var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("environment", new MockEnvironment());
        beans.registerBeanDefinition(
                "holders",
                BeanDefinitionBuilder.genericBeanDefinition(DliRepositoryFactoryBean.class)
                        .addConstructorArgValue(Holders.class.getName())
                        .getBeanDefinition());
        var context = generation(new InMemoryGeneratedFiles());

        new OliviaDbAotProcessor().processAheadOfTime(beans).applyTo(context, null);

        var hints = context.getRuntimeHints();
        assertThat(RuntimeHintsPredicates.proxies().forInterfaces(Holders.class))
                .accepts(hints);
        assertThat(RuntimeHintsPredicates.reflection().onType(Holder.class)).accepts(hints);
    }

    /** The whole starter goes through ahead-of-time processing, and finds the processor by itself. */
    @Test
    void theStarterIsProcessedAheadOfTime() throws java.io.IOException, ReflectiveOperationException {
        var application = new org.springframework.context.annotation.AnnotationConfigApplicationContext();
        application
                .getEnvironment()
                .getPropertySources()
                .addFirst(new org.springframework.core.env.MapPropertySource(
                        "test",
                        java.util.Map.of(
                                "oliviadb.client.url", "http://127.0.0.1:1",
                                "oliviadb.client.api-key", "k",
                                "oliviadb.model.schema", "shop",
                                "oliviadb.model.packages", "com.oliviadb.spring.client.modelshop")));
        application.register(Application.class);
        var files = new InMemoryGeneratedFiles();
        var context = generation(files);

        new org.springframework.context.aot.ApplicationContextAotGenerator().processAheadOfTime(application, context);
        context.writeGeneratedContent();

        assertThat(files.getGeneratedFileContent(GeneratedFiles.Kind.RESOURCE, OliviaDbAotProcessor.MODEL_CLASSES))
                .contains(Customer.class.getName());
        assertThat(RuntimeHintsPredicates.reflection().onType(Customer.class)).accepts(context.getRuntimeHints());
        // The starter makes the Db bean by reflection, with or without db-class: a native image needs its constructors.
        assertThat(context.getRuntimeHints().reflection().getTypeHint(com.oliviadb.client.dsl.Db.class))
                .isNotNull()
                .satisfies(hint -> assertThat(hint.getMemberCategories())
                        .contains(org.springframework.aot.hint.MemberCategory.INVOKE_DECLARED_CONSTRUCTORS));
    }

    /** Spring 6.2 (the Boot 3 starter) calls the name generator {@code ClassNameGenerator}, Spring 7 another. */
    private static DefaultGenerationContext generation(GeneratedFiles files) throws ReflectiveOperationException {
        String spring = "org.springframework.aot.generate.";
        Class<?> names;
        try {
            names = Class.forName(spring + "NameGenerator");
        } catch (ClassNotFoundException before7) {
            names = Class.forName(spring + "ClassNameGenerator");
        }
        Object generator =
                names.getConstructor(ClassName.class).newInstance(ClassName.get("com.oliviadb.spring.client", "Aot"));
        return DefaultGenerationContext.class
                .getConstructor(names, GeneratedFiles.class)
                .newInstance(generator, files);
    }

    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    @org.springframework.boot.autoconfigure.ImportAutoConfiguration({
        OliviaDbClientAutoConfiguration.class,
        OliviaDbModelAutoConfiguration.class
    })
    static class Application {}

    @Test
    void withoutTheModelOrADbClassThereIsNothingToAdd() {
        var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("environment", new MockEnvironment());
        assertThat(new OliviaDbAotProcessor().processAheadOfTime(beans)).isNull();
    }
}
