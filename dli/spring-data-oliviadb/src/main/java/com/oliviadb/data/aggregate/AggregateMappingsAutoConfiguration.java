// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import com.oliviadb.spring.client.OliviaDbClientAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.annotation.Import;

/**
 * Finds the generated {@code <Schema>Repositories} configuration from
 * {@code oliviadb.client.db-class} (see {@link GeneratedMappingsRegistrar}).
 */
@AutoConfiguration(before = OliviaDbClientAutoConfiguration.class)
@Import(GeneratedMappingsRegistrar.class)
public class AggregateMappingsAutoConfiguration {}
