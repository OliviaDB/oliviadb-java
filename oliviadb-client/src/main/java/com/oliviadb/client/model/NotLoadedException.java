// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

/**
 * A declared collection, or a value of a write not yet committed, was used.
 *
 * {@snippet :
 * import com.oliviadb.client.model.ConcurrentUpdateException;
 * import com.oliviadb.client.model.EntityDb;
 * import com.oliviadb.client.model.NotLoadedException;
 * import com.oliviadb.client.model.OutcomeUnknownException;
 * import com.oliviadb.client.model.StaleEntityException;
 * EntityDb db = null;
 * if (db != null) {
 *     try {
 *         db.repository(Object.class).get(db.ref(Object.class, "A1"));
 *     } catch (NotLoadedException | StaleEntityException | ConcurrentUpdateException e) {
 *         System.out.println(e.getMessage());
 *     } catch (OutcomeUnknownException e) {
 *         System.out.println(e.key());
 *     }
 * }
 * }
 */
public class NotLoadedException extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    NotLoadedException(String message) {
        super(message);
    }
}
