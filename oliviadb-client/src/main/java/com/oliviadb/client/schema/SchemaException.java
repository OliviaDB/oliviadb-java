// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.schema;

/** The classes do not describe a schema, or the tools could not run; the message names the class and field. */
public class SchemaException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public SchemaException(String message) {
        super(message);
    }

    public SchemaException(String message, Throwable cause) {
        super(message, cause);
    }

    /** {@code oliviadb schema plan} refused the change, or the development deploy is off. */
    public static final class DeployRefused extends SchemaException {
        private static final long serialVersionUID = 1L;

        public DeployRefused(String message) {
            super(message);
        }
    }
}
