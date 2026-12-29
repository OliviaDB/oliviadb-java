// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.slicemodel;

import com.oliviadb.client.model.EntityDb;
import com.oliviadb.client.model.Repository;
import org.springframework.stereotype.Component;

/** A model repository of the application: part of the slice. */
@Component
public class Items extends Repository<Item> {
    Items(EntityDb db) {
        super(db, Item.class);
    }
}
