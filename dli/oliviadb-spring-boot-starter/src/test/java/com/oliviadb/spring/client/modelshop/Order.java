// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client.modelshop;

import com.oliviadb.client.schema.Child;
import com.oliviadb.client.schema.Field;
import com.oliviadb.client.schema.Key;
import java.math.BigDecimal;

@Child(parent = Customer.class, unique = true)
public record Order(
        @Key(type = "string(36)") String number,
        @Field(number = 1, type = "decimal(12,2)") BigDecimal total) {}
