// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import java.util.function.Supplier;

/**
 * The application's source of access tokens (OliviaDB/oliviadb#1153): a bean of this type is what the HTTP client and
 * the native pool authenticate with, in place of {@code oliviadb.client.token} and {@code api-key}. The client keeps the
 * token and asks again shortly before a JWT's {@code exp} and after a 401.
 *
 * <p>Give the service's own token, never the current user's: the kept token is shared between all threads, so a
 * source that reads the signed-in user would send one user's token with another user's request.
 */
@FunctionalInterface
public interface OliviaDbTokenSupplier extends Supplier<String> {}
