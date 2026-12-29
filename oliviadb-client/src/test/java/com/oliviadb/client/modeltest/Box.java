// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import com.oliviadb.client.schema.Aggregate;
import com.oliviadb.client.schema.Field;
import com.oliviadb.client.schema.Key;

/** The root of the server-assigned keys' tests. */
@Aggregate
public record Box(
        @Key(type = "string(20)") String id,
        @Field(number = 1, type = "string(80)") String name) {}
