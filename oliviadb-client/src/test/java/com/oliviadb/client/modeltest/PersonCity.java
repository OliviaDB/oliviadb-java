// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import com.oliviadb.client.schema.Field;
import com.oliviadb.client.schema.Key;
import com.oliviadb.client.schema.Projection;

@Projection(Person.class)
public record PersonCity(@Key String id, @Field String city) {}
