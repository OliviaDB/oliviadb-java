// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

/**
 * A key of a node type the code may {@code put}: insert it and update every field a new node sets. A generated key record implements this only when its profile grants it, so a write the profile does not
 * grant does not compile ({@code spec/sdk-dsl.md} 3). The server decides every write as before.
 */
public interface CanPut extends NodeKey {}
