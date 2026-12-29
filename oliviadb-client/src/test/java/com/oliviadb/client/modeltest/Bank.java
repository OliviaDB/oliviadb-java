// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import com.oliviadb.client.model.EntityDb;
import com.oliviadb.client.schema.SchemaEmitter;

/** The schema of the model's live tests, from the classes themselves. */
final class Bank {
    private Bank() {}

    static final Class<?>[] CLASSES = {Person.class, PersonCity.class, Account.class, Entry.class};

    static String schema() {
        return SchemaEmitter.emit("bank", 1, Person.class, Account.class, Entry.class) + """

                profile app for service "app" {
                  consistency strong, as_of allowed
                  idempotency keep 1d
                  txn scope cross max 16 records
                  get    Person/{id}/**
                  get    Account/{id}/**
                  list   Person limit 100
                  list   Account limit 100
                  list   Account/{id}/Entry limit 100
                  insert Person
                  insert Account
                  insert Account/{id}/Entry
                  update Person/{id}
                  update Account/{id}
                  update Account/{id}/Entry/{seq}
                  delete Person/{id}
                  delete Account/{id}
                  delete Account/{id}/Entry/{seq}
                  lookup person_by_email -> Person
                  lookup person_by_city -> Person
                }

                profile plain for service "plain" {
                  consistency strong
                  get    Account/{id}/**
                  list   Account/{id}/Entry limit 100
                }
                """;
    }

    static EntityDb open(com.oliviadb.client.JsonTransport t) {
        return EntityDb.open(t, "bank", 1, CLASSES);
    }
}
