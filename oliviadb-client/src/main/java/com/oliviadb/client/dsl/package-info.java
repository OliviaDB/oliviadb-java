// SPDX-License-Identifier: Apache-2.0
/**
 * Typed models and queries: the runtime of the code {@code oliviadb codegen --lang java} generates
 * ({@code sdk-dsl.md} of the specification). Generated code holds the schema's models (records),
 * keys, paths, patches and new-node types, and the tables that describe them; every request is
 * made here, over HTTP ({@link com.oliviadb.client.OliviaDbClient}) or the native protocol
 * ({@link com.oliviadb.client.NativeClient}).
 *
 * <pre>{@code
 * var db = new BankDb(OliviaDbClient.builder(uri).apiKey(key).build());
 * Customer c = db.get(Customer.key("42")).tree().send();
 * db.txn(t -> {
 *     t.update(Customer.key("42").account("1001"), a -> a.addBalance(amount.negate()));
 *     t.update(Customer.key("42").account("1002"), a -> a.addBalance(amount));
 * });
 * }</pre>
 *
 * <p>A read's answer is decoded into the model from the node form the network API documents
 * ({@code docs/network-api.md}, "Native aggregates"): over HTTP its JSON, over the native protocol
 * the rows given in that form by the row reader ({@code Rows.toJson}). A node written with another
 * layout of its type than the one the generated code was made for (an older version of the schema)
 * is read by field number from that layout's fields (the connection's descriptors, or {@code GET
 * /v1/layouts/{id}} over HTTP), fields it lacks with their declared defaults ({@link
 * ModelType#adapt}); a field whose type conflicts is a {@link SchemaMismatchException} naming it,
 * never decoded by guess. A field the model requires and the answer
 * lacks or shows masked is a {@link DecodeException} naming it, never a default.
 *
 * <p>Grants are interfaces: a generated path implements {@link CanGet}, {@link CanTree}, {@link
 * CanUpdate}, {@link CanDelete} (a node) or {@link CanList}, {@link CanInsert} (a collection) only
 * when the profile it was generated for grants the operation, and the operations take a path
 * bounded by them, so that an operation the profile does not grant does not compile.
 */
package com.oliviadb.client.dsl;
