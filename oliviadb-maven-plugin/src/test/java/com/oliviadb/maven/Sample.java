// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.maven;

import com.oliviadb.client.schema.Aggregate;
import com.oliviadb.client.schema.Field;
import com.oliviadb.client.schema.Key;

/** A class the goal's test emits the schema of. */
@Aggregate
public record Sample(
        @Key(type = "string(12)") String id,
        @Field(number = 1, type = "string(40)") String name) {}
