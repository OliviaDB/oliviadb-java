// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import com.oliviadb.client.schema.Child;
import com.oliviadb.client.schema.Field;
import com.oliviadb.client.schema.Key;

@Child(parent = Account.class, unique = true)
public record Entry(
        @Key int seq,
        @Field(number = 1, type = "string(80)") String text) {}
