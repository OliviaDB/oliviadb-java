// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

import com.oliviadb.client.v2.Version;
import java.util.List;

/**
 * The stored result of a committed transaction.
 *
 * @param version the commit's version
 * @param receipts one per stored operation
 */
public record TxnResult(Version version, List<Receipt<?>> receipts) {}
