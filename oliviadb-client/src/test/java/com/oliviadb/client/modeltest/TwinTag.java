// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import com.oliviadb.client.schema.Child;
import com.oliviadb.client.schema.Field;
import com.oliviadb.client.schema.Key;

@Child(parent = TwinOrder.class, unique = true)
public class TwinTag {
    @Key(type = "string(8)")
    String name;

    @Field(number = 1, type = "string(8)")
    String text;

    TwinTag() {}

    TwinTag(String name, String text) {
        this.name = name;
        this.text = text;
    }
}
