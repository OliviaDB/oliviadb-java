// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import com.oliviadb.client.schema.Code;

public enum Status {
    @Code("A")
    ACTIVE,
    @Code("C")
    CLOSED
}
