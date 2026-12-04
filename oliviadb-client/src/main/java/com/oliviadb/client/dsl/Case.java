// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

/** A case of a variant: the discriminator's member it stands for, with the case's fields. */
public interface Case {
    /** The discriminator's member (its name in the schema). */
    String member();
}
