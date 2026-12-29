// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client.modelshop;

import com.oliviadb.client.model.Refusal;
import com.oliviadb.client.schema.Aggregate;
import com.oliviadb.client.schema.Field;
import com.oliviadb.client.schema.Key;
import java.math.BigDecimal;

@Aggregate
public class Customer {
    @Key(type = "string(32)")
    String id;

    @Field(number = 1, type = "string(80)")
    String name;

    @Field(number = 2, type = "decimal(12,2)")
    BigDecimal balance;

    Customer() {}

    Customer(String id, String name, String balance) {
        this.id = id;
        this.name = name;
        this.balance = new BigDecimal(balance);
    }

    public static final class NoMoney extends RuntimeException {
        private static final long serialVersionUID = 1L;

        NoMoney(Refusal refusal) {
            super("no money: " + refusal.address());
        }
    }
}
