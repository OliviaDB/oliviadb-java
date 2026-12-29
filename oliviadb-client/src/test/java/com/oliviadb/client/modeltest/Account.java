// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import com.oliviadb.client.model.Children;
import com.oliviadb.client.model.Refusal;
import com.oliviadb.client.schema.Aggregate;
import com.oliviadb.client.schema.ChildCollection;
import com.oliviadb.client.schema.Condition;
import com.oliviadb.client.schema.EntityVersion;
import com.oliviadb.client.schema.Field;
import com.oliviadb.client.schema.Key;
import com.oliviadb.client.v2.Version;

/** A mutable root with a declared condition, a value type, a version and children. */
@Aggregate
@Condition(name = "funds", value = "after balance >= 0", raises = Account.InsufficientFunds.class)
public class Account {
    public static final class InsufficientFunds extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final transient Refusal refusal;

        InsufficientFunds(Refusal refusal) {
            super("insufficient funds: " + refusal.address());
            this.refusal = refusal;
        }
    }

    @Key(type = "string(36)")
    String id;

    @Field(number = 1, type = "decimal(12,2)")
    Money balance;

    @Field(number = 2, type = "string(80)")
    String title;

    @Field(number = 3)
    long moves;

    @ChildCollection
    Children<Entry> entries;

    @EntityVersion
    Version version;

    Account() {}

    Account(String id, String balance, String title) {
        this.id = id;
        this.balance = Money.of(balance);
        this.title = title;
    }
}
