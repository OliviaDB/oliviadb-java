// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import com.oliviadb.client.model.Children;
import com.oliviadb.client.model.Refusal;
import com.oliviadb.client.schema.Aggregate;
import com.oliviadb.client.schema.ChildCollection;
import com.oliviadb.client.schema.Field;
import com.oliviadb.client.schema.Index;
import com.oliviadb.client.schema.Key;
import java.math.BigDecimal;

/** The class of the conformance file's schema ({@code shop} version 1). */
@Aggregate(alreadyExists = Customer.Duplicate.class)
@Index(name = "customer_by_email", fields = "email", unique = true)
public class Customer {
    public static final class Duplicate extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Duplicate(Refusal refusal) {
            super("duplicate " + refusal.address(), refusal.cause());
        }
    }

    @Key(type = "string(32)")
    String id;

    @Field(number = 1, type = "string(80)")
    String name;

    @Field(number = 2, type = "string(120)")
    String email;

    @Field(number = 3, type = "decimal(12,2)")
    BigDecimal balance;

    @ChildCollection
    Children<Order> orders;

    Customer() {}

    Customer(String id, String name, String email, String balance) {
        this.id = id;
        this.name = name;
        this.email = email;
        this.balance = new BigDecimal(balance);
    }
}
