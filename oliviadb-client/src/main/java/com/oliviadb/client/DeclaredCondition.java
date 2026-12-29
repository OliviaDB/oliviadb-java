// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

/**
 * A condition the schema declares on a node type ({@code condition NAME}, spec {@code schema.md} 4.21). The
 * generated code has one enum per type ({@code Account.Condition}): ask for its values with {@code
 * Guards.require}, and match a refusal back with {@link OliviaDbException.ConditionFailedException#condition}.
 */
public interface DeclaredCondition {
    /**
     * Returns the condition name declared in the schema.
     *
     * @return the condition's name in the schema
     */
    String conditionName();

    /**
     * Returns the node type path that declares this condition.
     *
     * @return the type path of the node type that declares it, as {@code Customer/Account}
     */
    String nodeType();
}
