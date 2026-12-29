// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.config;

import com.oliviadb.data.OliviaDbTemplate;
import com.oliviadb.data.ProgramCatalog;
import com.oliviadb.data.layout.RegistryLayoutHook;
import com.oliviadb.data.layout.WriterLayoutHook;
import com.oliviadb.data.mapping.OliviaDbMappingContext;
import com.oliviadb.dli.OliviaDbSystem;
import com.oliviadb.spring.DliTemplate;
import com.oliviadb.spring.OliviaDbAutoConfiguration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * Spring Data OliviaDB beans over the starter's {@link DliTemplate}: the mapping context, the
 * generated program ({@link ProgramCatalog}, PSB names from {@code oliviadb.data.psb-prefix}) and
 * the {@link OliviaDbTemplate}. Repositories come from {@code @EnableOliviaDbRepositories}.
 */
@AutoConfiguration(after = OliviaDbAutoConfiguration.class)
@ConditionalOnClass(name = "com.oliviadb.dli.OliviaDbSystem")
@ConditionalOnBean(DliTemplate.class)
@EnableConfigurationProperties(OliviaDbDataProperties.class)
public class OliviaDbDataAutoConfiguration {
    /** Creates the Spring Data {@link OliviaDbMappingContext} bean. */
    @Bean
    @ConditionalOnMissingBean
    public OliviaDbMappingContext oliviaDbMappingContext() {
        return new OliviaDbMappingContext();
    }

    /** Creates the {@link ProgramCatalog} bean managing generated PSBs for Spring Data entities. */
    @Bean
    @ConditionalOnMissingBean
    public ProgramCatalog oliviaDbProgramCatalog(OliviaDbSystem sys, DliTemplate dli, OliviaDbDataProperties p) {
        return new ProgramCatalog(sys, dli.runtime(), p.getPsbPrefix());
    }

    /** Creates the {@link OliviaDbTemplate} bean for Spring Data DL/I repositories. */
    @Bean
    @ConditionalOnMissingBean
    public OliviaDbTemplate oliviaDbTemplate(
            DliTemplate dli,
            OliviaDbMappingContext ctx,
            ProgramCatalog catalog,
            ObjectProvider<WriterLayoutHook> hooks,
            OliviaDbDataProperties p) {
        java.util.List<WriterLayoutHook> hs = new java.util.ArrayList<>();
        if (p.isRecordLayouts()) {
            hs.add(new RegistryLayoutHook());
        }
        hooks.orderedStream().forEach(hs::add);
        return new OliviaDbTemplate(dli, ctx, catalog, WriterLayoutHook.all(hs));
    }
}
