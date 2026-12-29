// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.v2;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.Function;

/** The operations of one transaction of the version 2 handle ({@code V2Db}). */
public final class Txn {
    private final List<ObjectNode> ops = new ArrayList<>() {
        @Override
        public boolean add(ObjectNode op) {
            if (sealed) {
                throw new IllegalStateException(
                        "the transaction was already sent: an operation added now would never reach the server");
            }
            return super.add(op);
        }
    };
    private boolean sealed;
    private String idempotencyKey;
    private final TxnReader reader;
    private final int attempt;
    /** The (path, version) pairs this run read itself: only such a version makes a run repeatable. */
    private final Set<String> seen = new HashSet<>();

    private final Set<String> bound = new HashSet<>();

    /**
     * No operation is taken from here on: the handle calls it when it sends the transaction, and when the run of
     * its function ends. A later operation throws {@link IllegalStateException}.
     */
    public void seal() {
        sealed = true;
    }

    /** A transaction with no handle to read through. */
    public Txn() {
        this(null, 1);
    }

    /**
     * A transaction that reads through {@code reader}: what a handle gives its function.
     *
     * @param reader the handle
     * @param attempt the number of the run of the function
     */
    public Txn(TxnReader reader, int attempt) {
        this.reader = reader;
        this.attempt = attempt;
    }

    /**
     * The number of the run of the function in {@code runTxn} (1, 2, ... after each 412): a function that
     * is run again sees it, and must not repeat side effects.
     *
     * @return the number of the run
     */
    public int attempt() {
        return attempt;
    }

    /**
     * Read a node now, with its version. The read is <b>not part of the transaction</b>: the commit does not
     * depend on it unless the version is given to {@link #unchangedSince} or {@code ifVersion}. For a read the commit
     * checks use {@link #read}.
     *
     * @param read the generated read
     * @param keys the keys of the levels, root first
     * @param <T> the read type
     * @return the node and its version
     */
    public <T> Versioned<T> peek(Function<com.fasterxml.jackson.databind.JsonNode, T> read, NodeKey... keys) {
        if (reader == null) {
            throw new WireException("this Txn has no handle to read with: use transaction or runTxn of V2Db");
        }
        Versioned<T> v = reader.getVersioned(read, keys);
        seen.add(NodeKey.path(List.of(keys)) + "\n" + v.version().toString());
        return v;
    }

    /**
     * {@link #peek} whose node is part of the transaction: the commit fails with a 412 when the node
     * changed after this read (spec {@code sdk-dsl.md} 3), and {@code runTxn} then runs the function again.
     * What is under the node is not covered: {@link #unchangedSinceAggregate} covers it.
     *
     * @param read the generated read
     * @param keys the keys of the levels, root first
     * @param <T> the read type
     * @return the node and its version
     */
    public <T> Versioned<T> read(Function<com.fasterxml.jackson.databind.JsonNode, T> read, NodeKey... keys) {
        Versioned<T> v = peek(read, keys);
        unchangedSince(v.version(), keys);
        return v;
    }

    /**
     * The number of the step just made: the place of its result in {@link Written#results()}.
     *
     * @return the number
     * @throws IllegalStateException when there is no step yet
     */
    public int lastStep() {
        if (ops.isEmpty()) {
            throw new IllegalStateException("the transaction has no step yet");
        }
        return ops.size() - 1;
    }

    /**
     * The transaction applies only if the node is as it was at {@code version} (412 otherwise).
     *
     * @param version the version
     * @param keys the keys of the levels, root first
     */
    public void unchangedSince(Version version, NodeKey... keys) {
        ops.add(op("unchanged", List.of(keys)).put("since", version.toString()));
    }

    /**
     * The transaction applies only if the node <b>and everything under it</b> is as it was at
     * {@code version}: a child added, changed or removed since is a change (412). The server refuses it
     * under a profile with {@code rows} rules in the aggregate and above 100,000 nodes.
     *
     * @param version the version
     * @param keys the keys of the levels, root first
     */
    public void unchangedSinceAggregate(Version version, NodeKey... keys) {
        ops.add(op("unchanged", List.of(keys)).put("since", version.toString()).put("scope", "aggregate"));
    }

    /**
     * Read the node, give its model to {@code f}, and write the patch {@code f} returns on the condition that
     * the node is unchanged since the read. An empty answer writes nothing, and the transaction still depends
     * on the read.
     *
     * @param read the generated read
     * @param keys the keys of the levels, root first
     * @param f makes the patch from the node
     * @param <T> the read type
     */
    public <T> void updateChecked(
            Function<com.fasterxml.jackson.databind.JsonNode, T> read,
            Keys<? extends CanUpdate> keys,
            Function<T, Optional<? extends Fields>> f) {
        NodeKey[] levels = keys.list().toArray(new NodeKey[0]);
        Versioned<T> v = peek(read, levels);
        Optional<? extends Fields> patch = f.apply(v.model());
        if (patch.isEmpty()) {
            unchangedSince(v.version(), levels);
        } else {
            update(patch.get(), keys, Guards.none().ifVersion(v.version()));
        }
    }

    /**
     * A precondition on field values: the transaction fails with 412, and {@code runTxn} does not run it
     * again, when a field differs. Changes of other fields do not count.
     *
     * @param cond the generated condition ({@code new LedgerCond(..)})
     * @param keys the keys of the levels, root first
     */
    public void check(Cond cond, NodeKey... keys) {
        ObjectNode o = op("check", List.of(keys));
        o.set("where", Condition.of(null, cond).cond());
        ops.add(o);
    }

    /**
     * An update whose {@code add} of {@code field} (the wire name) is bound to {@code name} (letters, digits,
     * {@code _}): a later {@link #insertBound} of this transaction uses the new value as its key, without a
     * read.
     *
     * @param patch the generated patch
     * @param keys the keys of the levels, root first
     * @param name the name of the value
     * @param field the field's wire name
     * @return the bound value
     */
    public BoundValue updateAs(Fields patch, Keys<? extends CanUpdate> keys, String name, String field) {
        if (!patch.toAdd().has(field)) {
            throw new WireException("updateAs: the patch has no add of " + field);
        }
        update(patch, keys, Guards.none());
        ops.get(ops.size() - 1).putObject("as").put(name, field);
        bound.add(name);
        return new BoundValue(name, ops.size() - 1, field);
    }

    /**
     * {@code draft} as a new node whose last key part (one integer or decimal) is the value bound by {@link
     * #updateAs} earlier in this transaction. {@code type} and {@code parents} as for {@link #insertAuto}.
     *
     * @param draft the generated draft
     * @param value the bound value
     * @param type the generated key's type
     * @param parents the keys of the levels above, root first
     */
    public void insertBound(
            Fields draft, BoundValue value, KeyType<? extends CanInsert> type, List<? extends NodeKey> parents) {
        if (!bound.contains(value.name())) {
            throw new WireException("$" + value.name() + " is not bound in this transaction");
        }
        ObjectNode o = autoOp(draft, type, parents);
        String path = o.get("path").asText();
        o.put("path", path.substring(0, path.length() - 1) + "$" + value.name());
        ops.add(o);
    }

    /**
     * Whether another run can succeed where this one was refused: the version the refused operation states
     * was read by this run. A version the caller gave is the same in every run (OliviaDB/oliviadb#351).
     *
     * @param opIndex the refused operation, when the refusal names it
     * @return whether to run again
     */
    public boolean mayRunAgain(OptionalInt opIndex) {
        List<String> guards = new ArrayList<>(ops.size());
        for (ObjectNode op : ops) {
            com.fasterxml.jackson.databind.JsonNode v = op.has("since") ? op.get("since") : op.get("if_version");
            guards.add(v == null ? null : op.path("path").asText() + "\n" + v.asText());
        }
        if (opIndex.isPresent() && opIndex.getAsInt() < guards.size()) {
            String guard = guards.get(opIndex.getAsInt());
            return guard != null && seen.contains(guard);
        }
        guards.removeIf(java.util.Objects::isNull);
        return !guards.isEmpty() && seen.containsAll(guards);
    }

    /**
     * The operations collected so far.
     *
     * @return the operations
     */
    public List<ObjectNode> ops() {
        return ops;
    }

    /**
     * The idempotency key (1 to 255 characters), or null.
     *
     * @return the key
     */
    public String idempotencyKey() {
        return idempotencyKey;
    }

    /**
     * Send the transaction under this idempotency key: a repeat answers the stored result ({@link
     * Written#replayed()}).
     *
     * @param key 1 to 255 characters
     * @return this
     */
    public Txn idempotencyKey(String key) {
        int n = key == null ? 0 : key.codePointCount(0, key.length());
        if (n < 1 || n > 255) {
            throw new WireException("idempotency key: 1 to 255 characters");
        }
        this.idempotencyKey = key;
        return this;
    }

    private String txnId;

    /**
     * The transaction handle the caller gave, or null.
     *
     * @return the handle
     */
    public String txnId() {
        return txnId;
    }

    /**
     * Send the transaction under this transaction handle ({@code TxnId.create(..)}, stored by the caller),
     * so that {@code outcome} can be asked about it (capability {@code txn.id}).
     *
     * @param id the handle
     * @return this
     */
    public Txn txnId(String id) {
        this.txnId = java.util.Objects.requireNonNull(id);
        return this;
    }

    private static ObjectNode op(String op, List<? extends NodeKey> keys) {
        return JsonNodeFactory.instance.objectNode().put("op", op).put("path", NodeKey.path(keys));
    }

    /**
     * An insert of {@code draft} at the node the keys name (the last key is the new node's).
     *
     * @param draft the generated draft
     * @param keys the keys of the levels, root first
     */
    public void insert(Fields draft, Keys<? extends CanInsert> keys) {
        ObjectNode o = op("insert", keys.list());
        o.set("fields", draft.toFields());
        ops.add(o);
    }

    /**
     * An insert whose node comes back as the type {@code read} builds ({@code returning}).
     *
     * @param draft the generated draft
     * @param keys the keys of the levels, root first
     * @param read the generated read function
     * @param <T> the read type
     * @return the handle {@link Written#get} reads after the commit
     */
    public <T> Written.Handle<T> insert(
            Fields draft, Keys<? extends CanInsert> keys, Function<com.fasterxml.jackson.databind.JsonNode, T> read) {
        insert(draft, keys);
        ops.get(ops.size() - 1).put("returning", true);
        return new Written.Handle<>(ops.size() - 1, read, keys.list());
    }

    /**
     * An insert of a node whose last key part the server assigns ({@code auto per_parent}): the operation goes to
     * {@code .../Type/+}. The new node's path is in the answer ({@link Written.Result#path()}).
     *
     * @param draft the generated draft
     * @param type the generated key's type ({@code AccountKey.TYPE})
     * @param parents the keys of the levels above, root first
     */
    public void insertAuto(Fields draft, KeyType<? extends CanInsert> type, List<? extends NodeKey> parents) {
        ops.add(autoOp(draft, type, parents));
    }

    /**
     * {@link #insertAuto} whose node comes back as the type {@code read} builds; its key is taken from the answer's
     * path.
     *
     * @param draft the generated draft
     * @param type the generated key's type
     * @param parents the keys of the levels above, root first
     * @param read the generated read function
     * @param <T> the read type
     * @return the handle {@link Written#get} reads after the commit
     */
    public <T> Written.Handle<T> insertAuto(
            Fields draft,
            KeyType<? extends CanInsert> type,
            List<? extends NodeKey> parents,
            Function<com.fasterxml.jackson.databind.JsonNode, T> read) {
        ObjectNode o = autoOp(draft, type, parents);
        o.put("returning", true);
        ops.add(o);
        return new Written.Handle<>(ops.size() - 1, read, List.of(type));
    }

    private static ObjectNode autoOp(Fields draft, KeyType type, List<? extends NodeKey> parents) {
        String above = parents.isEmpty() ? "" : NodeKey.path(parents) + "/";
        String t = type.tpath();
        ObjectNode o = JsonNodeFactory.instance
                .objectNode()
                .put("op", "insert")
                .put("path", above + KeyText.encodePart(t.substring(t.lastIndexOf('/') + 1)) + "/+");
        o.set("fields", draft.toFields());
        return o;
    }

    /**
     * A {@code put}: {@code draft} as the node the keys name, updating it when it is there and inserting it when it
     * is not (native-protocol.md 4.11); the answer's op says which.
     *
     * @param draft the generated draft
     * @param keys the keys of the levels, root first
     * @param g the conditions
     */
    public void put(Fields draft, Keys<? extends CanPut> keys, Guards g) {
        ObjectNode o = op("put", keys.list());
        o.set("fields", draft.toFields());
        g.into(o, true);
        ops.add(o);
    }

    /**
     * A {@code put} whose node comes back as the type {@code read} builds.
     *
     * @param draft the generated draft
     * @param keys the keys of the levels, root first
     * @param g the conditions
     * @param read the generated read function
     * @param <T> the read type
     * @return the handle {@link Written#get} reads after the commit
     */
    public <T> Written.Handle<T> put(
            Fields draft,
            Keys<? extends CanPut> keys,
            Guards g,
            Function<com.fasterxml.jackson.databind.JsonNode, T> read) {
        put(draft, keys, g.returnsValues() ? g : g.returning());
        return new Written.Handle<>(ops.size() - 1, read, keys.list());
    }

    /**
     * An update.
     *
     * @param patch the generated patch
     * @param keys the keys of the levels, root first
     * @param g the conditions
     */
    public void update(Fields patch, Keys<? extends CanUpdate> keys, Guards g) {
        ObjectNode fields = patch.toFields();
        ObjectNode add = patch.toAdd();
        if (fields.isEmpty() && add.isEmpty()) {
            throw new WireException("the patch sets and adds no field (a member left out stays)");
        }
        ObjectNode o = op("update", keys.list());
        if (!fields.isEmpty() || add.isEmpty()) {
            o.set("fields", fields);
        }
        if (!add.isEmpty()) {
            o.set("add", add);
        }
        g.into(o, true);
        ops.add(o);
    }

    /**
     * An update whose node comes back as the type {@code read} builds.
     *
     * @param patch the generated patch
     * @param keys the keys of the levels, root first
     * @param g the conditions
     * @param read the generated read function ({@code Account::fromWire})
     * @param <T> the read type
     * @return the handle {@link Written#get} reads after the commit
     */
    public <T> Written.Handle<T> update(
            Fields patch,
            Keys<? extends CanUpdate> keys,
            Guards g,
            Function<com.fasterxml.jackson.databind.JsonNode, T> read) {
        update(patch, keys, g.returnsValues() ? g : g.returning());
        return new Written.Handle<>(ops.size() - 1, read, keys.list());
    }

    /**
     * A delete.
     *
     * @param keys the keys of the levels, root first
     * @param g the conditions ({@code where}, {@code ifVersion}, {@code ifExists})
     */
    public void delete(Keys<? extends CanDelete> keys, Guards g) {
        ObjectNode o = op("delete", keys.list());
        g.into(o, false);
        ops.add(o);
    }
}
