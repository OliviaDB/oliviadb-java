// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.oliviadb.client.dsl.Path;
import com.oliviadb.client.dsl.Ref;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.json.JsonMapper;

/**
 * OliviaDB/oliviadb#112: Spring Boot 4's {@code JsonMapper} is Jackson 3, and Jackson 2's module
 * is not registered on it: a {@code Path} was written as {@code {}} and a {@code Ref} as {@code
 * {"text":...,"none":...}}. With the starter the mapper has the module.
 */
class JacksonRegistrationTest {
    record Account(String number, Path path, Ref<Account> owner, Ref<Account> none) {}

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withConfiguration(
                    AutoConfigurations.of(JacksonAutoConfiguration.class, OliviaDbJacksonAutoConfiguration.class));

    @Test
    void theBootMapperWritesAndReadsAPathAndARef() {
        context.run(app -> {
            assertThat(app).hasNotFailed().hasSingleBean(OliviaDbJackson3Module.class);
            JsonMapper mapper = app.getBean(JsonMapper.class);
            Account a = new Account("A-1", Path.of("Customer/C1/Account/A-1"), new Ref<>("C1"), new Ref<>(""));
            String json = mapper.writeValueAsString(a);
            assertThat(json)
                    .isEqualTo(
                            "{\"number\":\"A-1\",\"path\":\"Customer/C1/Account/A-1\",\"owner\":\"C1\",\"none\":null}");
            assertThat(mapper.readValue(json, Account.class)).isEqualTo(a);
        });
    }

    @Test
    void anApplicationsOwnModuleBeanIsKept() {
        context.withBean(OliviaDbJackson3Module.class, OliviaDbJackson3Module::new)
                .run(app -> assertThat(app).hasNotFailed().hasSingleBean(OliviaDbJackson3Module.class));
    }

    record Entry(String id, Path path) {}

    record Owner(String id, com.oliviadb.client.dsl.Children<Entry> entries, Path path) {}

    /** OliviaDB/oliviadb#267: the Boot mapper reads a generated model back, as {@code @RequestBody} does. */
    @Test
    void theBootMapperReadsAModelWithChildrenBack() {
        context.run(app -> {
            JsonMapper mapper = app.getBean(JsonMapper.class);
            Owner read = new Owner(
                    "C1",
                    com.oliviadb.client.dsl.Children.of(
                            java.util.List.of(new Entry("1", Path.of("Customer/C1/Entry/1")))),
                    Path.of("Customer/C1"));
            String json = mapper.writeValueAsString(read);
            assertThat(json).contains("\"entries\":[{\"id\":\"1\"");
            assertThat(mapper.readValue(json, Owner.class)).isEqualTo(read);
            Owner unread = new Owner("C1", com.oliviadb.client.dsl.Children.notRead(), Path.of("Customer/C1"));
            String none = mapper.writeValueAsString(unread);
            assertThat(none).contains("\"entries\":null");
            assertThat(mapper.readValue(none, Owner.class).entries().isRead()).isFalse();
        });
    }

    @Test
    void theModuleIsFoundByTheServiceLoader() {
        assertThat(java.util.ServiceLoader.load(tools.jackson.databind.JacksonModule.class).stream()
                        .anyMatch(m -> m.type() == OliviaDbJackson3Module.class))
                .isTrue();
    }
}
