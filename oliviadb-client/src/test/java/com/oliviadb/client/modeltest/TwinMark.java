// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import com.oliviadb.client.schema.Child;
import com.oliviadb.client.schema.Field;
import com.oliviadb.client.schema.Key;

@Child(parent = TwinItem.class, unique = true)
public class TwinMark {
    @Key(type = "string(8)")
    String name;

    @Field(number = 1, type = "string(8)")
    String text;

    TwinMark() {}

    TwinMark(String name, String text) {
        this.name = name;
        this.text = text;
    }
}
