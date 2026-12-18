// SPDX-License-Identifier: Apache-2.0
/**
 * The 0.6 typed facade, "v2" (design {@code sdk-0.6}, section 17.2): additive, beside the frozen v1
 * surface of {@code com.oliviadb.client.dsl}. Code that {@code oliviadb codegen --api 2 --lang java}
 * writes imports from here. It mirrors the Rust SDK's {@code oliviadb::v2}: {@link Version}, exact
 * decimals ({@link Decimals}), key text ({@link KeyText}), the retry controller ({@link Retry}),
 * {@link Reported}, and the wire forms of generated read, draft and patch types ({@link Codecs}).
 */
package com.oliviadb.client.v2;
