// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import java.util.List;

/**
 * A batch of the change stream and the position after it.
 *
 * @param <C> what a change's node is
 * @param changes the records
 * @param position where to resume
 */
public record Changes<C>(List<Change<C>> changes, String position) {}
