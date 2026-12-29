// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import com.oliviadb.client.schema.Child;
import com.oliviadb.client.schema.Field;
import com.oliviadb.client.schema.Index;
import com.oliviadb.client.schema.Key;

@Child(parent = TwinShop.class, duplicate = true)
@Index(
        name = "twin_orders",
        fields = {"status", "at"})
public class TwinOrder {
    @Key(type = "string(8)")
    String number;

    @Field(number = 1, type = "string(36)")
    String status;

    @Field(number = 2)
    long at;

    @Field(number = 3, type = "string(16)")
    String note;

    TwinOrder() {}

    TwinOrder(String number, String status, long at, String note) {
        this.number = number;
        this.status = status;
        this.at = at;
        this.note = note;
    }
}
