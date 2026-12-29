// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.schema;

/** The classes do not describe a schema, or the tools could not run; the message names the class and field. */
public class SchemaException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /** Creates a schema exception naming the offending class, field, or tool failure. */
    public SchemaException(String message) {
        super(message);
    }

    /** Creates a schema exception with the given message and underlying cause. */
    public SchemaException(String message, Throwable cause) {
        super(message, cause);
    }

    /** {@code oliviadb schema plan} refused the change, or the development deploy is off. */
    public static final class DeployRefused extends SchemaException {
        private static final long serialVersionUID = 1L;

        /** Creates a deployment-refused exception with diagnostic message {@code message}. */
        public DeployRefused(String message) {
            super(message);
        }
    }
}
