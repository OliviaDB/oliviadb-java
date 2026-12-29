// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import com.oliviadb.client.model.Ref;
import com.oliviadb.client.schema.Aggregate;
import com.oliviadb.client.schema.Field;
import com.oliviadb.client.schema.Key;
import com.oliviadb.client.schema.Profile;
import java.util.Optional;

@Aggregate
@Profile(
        name = "app",
        service = "app",
        settings = {"consistency strong", "idempotency keep 1d", "txn scope cross"},
        grants = {
            "get TwinShop/{id}/**",
            "insert TwinShop",
            "update TwinShop/{id}",
            "insert TwinShop/{id}/TwinOrder",
            "update TwinShop/{id}/TwinOrder/{number}",
            "delete TwinShop/{id}/TwinOrder/{number}",
            "insert TwinShop/{id}/TwinItem",
            "update TwinShop/{id}/TwinItem/{number}",
            "delete TwinShop/{id}/TwinItem/{number}",
            "insert TwinShop/{id}/TwinOrder/{number}/TwinTag",
            "insert TwinShop/{id}/TwinItem/{number}/TwinMark",
            "insert TwinShop/{id}/TwinNote",
            "update TwinShop/{id}/TwinNote/*",
            "delete TwinShop/{id}/TwinNote/*",
            "lookup twin_orders -> TwinShop",
            "lookup twin_items -> TwinShop"
        })
public class TwinShop {
    @Key(type = "string(36)")
    String id;

    @Field(number = 1)
    Optional<Ref<TwinOrder>> pick = Optional.empty();

    TwinShop() {}

    TwinShop(String id) {
        this.id = id;
    }
}
