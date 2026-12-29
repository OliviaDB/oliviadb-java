// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client.modelshop;

import com.oliviadb.client.model.EntityDb;
import com.oliviadb.client.model.Repository;
import org.springframework.stereotype.Component;

@Component
public class Customers extends Repository<Customer> {
    Customers(EntityDb db) {
        super(db, Customer.class);
    }
}
