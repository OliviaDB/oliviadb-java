// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client.modelshop;

import com.oliviadb.client.model.EntityDb;
import com.oliviadb.client.model.Tx;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The shop's order: take the money and record the order, both or neither. */
@Service
public class Shop {
    private final EntityDb db;
    private final Customers customers;

    Shop(EntityDb db, Customers customers) {
        this.db = db;
        this.customers = customers;
    }

    @Transactional
    public void place(String id, Order order) {
        Tx tx = db.current().orElseThrow();
        var customer = db.ref(Customer.class, id);
        tx.check(customer, Customer_.BALANCE.ge(order.total()), Customer.NoMoney.class);
        tx.increment(customer, Customer_.BALANCE, order.total().negate());
        tx.insertUnder(customer, order);
    }

    @Transactional
    public void rename(String id, String name) {
        Customer c = customers.get(db.ref(Customer.class, id));
        c.name = name;
        db.save(c);
    }

    @Transactional
    public void placeAndFail(String id, Order order) {
        place(id, order);
        throw new ArithmeticException("after the order");
    }
}
