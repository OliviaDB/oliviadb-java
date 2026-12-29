// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import com.oliviadb.client.schema.Child;
import com.oliviadb.client.schema.Field;
import com.oliviadb.client.schema.Key;

/** Its key is assigned by the server where {@code seq} is null. */
@Child(parent = Box.class, unique = true)
public record Slip(
        @Key(type = "int64") Long seq,
        @Field(number = 1, type = "string(80)") String text) {}
