// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import com.oliviadb.client.schema.Child;
import com.oliviadb.client.schema.Field;

@Child(parent = TwinShop.class, ordered = true)
public class TwinNote {
    @Field(number = 1, type = "string(16)")
    String text;

    TwinNote() {}

    TwinNote(String text) {
        this.text = text;
    }
}
