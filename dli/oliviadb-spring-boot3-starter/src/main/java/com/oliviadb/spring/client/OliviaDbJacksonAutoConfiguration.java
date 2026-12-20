// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import com.oliviadb.client.dsl.Db;
import com.oliviadb.client.dsl.OliviaDbJacksonModule;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * Spring Boot 3 form of the Jackson registration (OliviaDB/oliviadb#112, #681): Boot 3's {@code
 * ObjectMapper} is Jackson 2, so the module that makes generated models JSON-serialisable is {@link
 * OliviaDbJacksonModule}; Boot adds every {@code Module} bean to its mapper. Independent of {@code
 * oliviadb.client.*}: an application that only serves the models needs it too. (The Boot 4 module has
 * the Jackson 3 module as well.)
 */
@AutoConfiguration(before = org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration.class)
@ConditionalOnClass(Db.class)
public class OliviaDbJacksonAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnClass(name = "com.fasterxml.jackson.databind.Module")
    OliviaDbJacksonModule oliviaDbJacksonModule() {
        return new OliviaDbJacksonModule();
    }
}
