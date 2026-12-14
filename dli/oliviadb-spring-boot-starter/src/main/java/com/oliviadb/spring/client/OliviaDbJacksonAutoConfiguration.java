// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import com.oliviadb.client.dsl.Db;
import com.oliviadb.client.dsl.OliviaDbJacksonModule;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registers the modules that make generated models JSON-serialisable (OliviaDB/oliviadb#112):
 * {@link OliviaDbJackson3Module} for Spring Boot 4's Jackson 3 {@code JsonMapper} and {@link
 * OliviaDbJacksonModule} for Jackson 2 where Boot's Jackson 2 support is on the classpath. Boot
 * adds every {@code JacksonModule} (3) and {@code Module} (2) bean to its mapper. Independent of
 * {@code oliviadb.client.*}: an application that only serves the models needs it too.
 */
@AutoConfiguration(
        beforeName = {
            "org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration",
            "org.springframework.boot.jackson2.autoconfigure.Jackson2AutoConfiguration"
        })
@ConditionalOnClass(Db.class)
public class OliviaDbJacksonAutoConfiguration {
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "tools.jackson.databind.JacksonModule")
    static class Jackson3 {
        @Bean
        @ConditionalOnMissingBean
        OliviaDbJackson3Module oliviaDbJackson3Module() {
            return new OliviaDbJackson3Module();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.boot.jackson2.autoconfigure.Jackson2AutoConfiguration")
    static class Jackson2 {
        @Bean
        @ConditionalOnMissingBean
        OliviaDbJacksonModule oliviaDbJacksonModule() {
            return new OliviaDbJacksonModule();
        }
    }
}
