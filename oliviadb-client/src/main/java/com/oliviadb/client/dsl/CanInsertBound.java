// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

/** A collection that can insert a row with a single numeric key bound earlier in the transaction. */
public interface CanInsertBound<K extends Number, V> extends CanInsert {}
