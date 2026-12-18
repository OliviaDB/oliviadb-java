// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate.genpkg;

import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.dsl.Db;

/** Stands for a generated Db class. */
public class GenDb extends Db {
    public GenDb(OliviaDbClient client) {
        super(client);
    }
}
