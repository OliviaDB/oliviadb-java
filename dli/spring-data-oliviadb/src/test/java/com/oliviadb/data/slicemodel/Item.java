// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.slicemodel;

import com.oliviadb.client.schema.Aggregate;
import com.oliviadb.client.schema.Field;
import com.oliviadb.client.schema.Key;

@Aggregate
public record Item(
        @Key(type = "string(20)") String id,
        @Field(type = "string(80)") String name) {}
