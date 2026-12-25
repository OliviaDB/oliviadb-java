// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import com.oliviadb.client.OliviaDbException;
import com.oliviadb.client.dsl.CanDelete;
import com.oliviadb.client.dsl.CanGet;
import com.oliviadb.client.dsl.CanList;
import com.oliviadb.client.dsl.CanPut;
import com.oliviadb.client.dsl.CanUpdate;
import com.oliviadb.client.dsl.CollPath;
import com.oliviadb.client.dsl.Db;
import com.oliviadb.client.dsl.LookupHit;
import com.oliviadb.client.dsl.Many;
import com.oliviadb.client.dsl.NodePath;
import com.oliviadb.client.dsl.Page;
import com.oliviadb.client.dsl.Unique;
import com.oliviadb.client.dsl.Versioned;
import com.oliviadb.spring.client.AggregateTemplate;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.springframework.util.Assert;

/** Binds a repository to generated, profile-specific paths and insert models. Configure as a bean. */
public final class AggregateMapping<M, ID> {
    final Class<M> modelType;
    final Class<ID> idType;
    final String keyProperty;
    final Function<M, ID> id;
    final Function<ID, NodePath<M>> path;
    final BiFunction<AggregateTemplate<?>, ID, Optional<M>> find;
    /** One batch read (at most 100 ids) of the roots: an item per id, a 404 item for a missing one. */
    final BiFunction<AggregateTemplate<?>, java.util.List<ID>, com.oliviadb.client.dsl.Batch<M>> findMany;

    final BiFunction<Db, ID, Db.Get<M>> get;
    final Function<AggregateTemplate<?>, Db.ListReq<M>> list;
    final BiConsumer<AggregateTemplate<?>, M> put;
    final BiConsumer<AggregateTemplate<?>, M> insert;
    BiConsumer<AggregateTemplate<?>, ID> delete;
    final int maxPageSize;
    final AggregateEntityMetadata<M> metadata;
    final Map<String, Index<M>> indexes = new LinkedHashMap<>();
    Comparator<ID> keyOrder;
    String leadingKeyPart;
    Function<M, Long> version;
    boolean readVersionConfigured;
    BiConsumer<AggregateTemplate<?>, M> children;
    BiFunction<Db, ID, Db.TreeGet<M>> treeGet;
    /** Only for a child mapping ({@link #child}): the parent's id type, the id's parent part, and the listing and insert under a parent. */
    Class<?> parentType;

    Function<ID, ?> parentOf;
    BiFunction<AggregateTemplate<?>, Object, Db.ListReq<M>> listUnder;
    Function<Object, java.util.OptionalInt> grantUnder;
    InsertUnder<M> insertUnder;

    @FunctionalInterface
    interface InsertUnder<M> {
        void accept(AggregateTemplate<?> template, Object parent, M model);
    }

    private <N, P extends CanGet & CanUpdate<?> & CanDelete & NodePath<M>, C extends CanList & CanPut & CollPath<M, N>>
            AggregateMapping(
                    Class<M> modelType,
                    Class<ID> idType,
                    String keyProperty,
                    Function<M, ID> id,
                    Function<ID, P> key,
                    C all,
                    Function<M, N> newNode) {
        Assert.hasText(keyProperty, "keyProperty must name the id property for Spring Data Sort");
        this.modelType = modelType;
        this.idType = idType;
        this.keyProperty = keyProperty;
        this.id = id;
        this.path = key::apply;
        this.metadata = AggregateEntityMetadata.inspect(modelType);
        this.version = this.metadata::readVersion;
        this.find = (t, value) -> {
            try {
                Versioned<M> v = t.getVersioned(key.apply(value));
                return Optional.of(this.metadata.withVersion(v.model(), v.version()));
            } catch (OliviaDbException | org.springframework.dao.DataRetrievalFailureException failure) {
                if (isNotFound(failure)) {
                    return Optional.empty();
                }
                throw failure;
            }
        };
        this.findMany = (t, values) -> t.getAll(values.stream().map(key).toList());
        this.get = (db, value) -> db.get(key.apply(value));
        this.list = t -> t.listing(all);
        this.put = (t, model) -> t.put(key.apply(id.apply(model)), all, newNode.apply(model));
        this.insert = (t, model) -> {
            if (!(all instanceof com.oliviadb.client.dsl.CanInsert)) {
                throw new UnsupportedOperationException(modelType.getName()
                        + ": a new entity is inserted, but its collection has no plain insert"
                        + " (server-assigned keys); use the generated insert instead");
            }
            if (children == null) {
                refuseUnwrittenChildren(modelType, model);
            }
            insertInto(t, all, newNode.apply(model));
            if (children != null) {
                children.accept(t, model);
            }
        };
        this.delete = (t, value) -> t.deleteIfExists(key.apply(value));
        this.maxPageSize = all.grantLimit().isEmpty()
                ? 1000
                : Math.min(1000, all.grantLimit().getAsInt());
    }

    private <N, P extends CanGet & NodePath<M>, C extends CanList & CollPath<M, N>> AggregateMapping(
            Class<M> modelType,
            Class<ID> idType,
            String keyProperty,
            Function<M, ID> id,
            Function<ID, P> key,
            C all,
            Function<M, N> newNode,
            String missing) {
        Assert.hasText(keyProperty, "keyProperty must name the id property for Spring Data Sort");
        this.modelType = modelType;
        this.idType = idType;
        this.keyProperty = keyProperty;
        this.id = id;
        this.path = key::apply;
        this.metadata = AggregateEntityMetadata.inspect(modelType);
        this.version = this.metadata::readVersion;
        this.find = (t, value) -> {
            try {
                Versioned<M> v = t.getVersioned(key.apply(value));
                return Optional.of(this.metadata.withVersion(v.model(), v.version()));
            } catch (OliviaDbException | org.springframework.dao.DataRetrievalFailureException failure) {
                if (isNotFound(failure)) {
                    return Optional.empty();
                }
                throw failure;
            }
        };
        this.get = (db, value) -> db.get(key.apply(value));
        this.findMany = (t, values) -> t.getAll(values.stream().map(key).toList());
        this.list = t -> t.listing(all);
        // A read-only mapping of a profile that shows a field only masked names the field and what
        // to do instead: the stored value cannot be sent back, whatever the grants are.
        List<String> masked = newNode == null ? maskedFields(all.type()) : List.of();
        this.put = (t, model) -> {
            throw masked.isEmpty()
                    ? refused(modelType, "save of an existing entity", missing)
                    : refusedMasked(modelType, "save of an existing entity", masked);
        };
        if (newNode == null || !(all instanceof com.oliviadb.client.dsl.CanInsert)) {
            this.insert = (t, model) -> {
                throw masked.isEmpty() ? refused(modelType, "save", missing) : refusedMasked(modelType, "save", masked);
            };
        } else {
            this.insert = (t, model) -> {
                if (children == null) {
                    refuseUnwrittenChildren(modelType, model);
                }
                insertInto(t, all, newNode.apply(model));
                if (children != null) {
                    children.accept(t, model);
                }
            };
        }
        this.delete = (t, value) -> {
            throw masked.isEmpty()
                    ? refused(modelType, "delete", "the profile's delete grant")
                    : new UnsupportedOperationException(modelType.getSimpleName()
                            + ": delete is not available: this repository is read-only, because the profile shows "
                            + String.join(", ", masked)
                            + " only masked. Delete with AggregateTemplate.delete(path), under the profile's delete"
                            + " grant");
        };
        this.maxPageSize = all.grantLimit().isEmpty()
                ? 1000
                : Math.min(1000, all.grantLimit().getAsInt());
    }

    private <
                    PID,
                    N,
                    P extends CanGet & NodePath<M>,
                    C extends CanList & com.oliviadb.client.dsl.CanInsert & CollPath<M, N>>
            AggregateMapping(
                    Class<M> modelType,
                    Class<ID> idType,
                    Class<PID> parentType,
                    String keyProperty,
                    Function<M, ID> id,
                    Function<ID, PID> parentOf,
                    Function<ID, P> key,
                    Function<PID, C> collection,
                    Function<M, N> newNode) {
        Assert.hasText(keyProperty, "keyProperty must name the id property for Spring Data Sort");
        Assert.notNull(parentType, "parentType must not be null");
        Assert.notNull(collection, "collection must not be null");
        Assert.notNull(newNode, "newNode must not be null");
        this.modelType = modelType;
        this.idType = idType;
        this.keyProperty = keyProperty;
        this.id = id;
        this.path = key::apply;
        this.metadata = AggregateEntityMetadata.inspect(modelType);
        this.version = this.metadata::readVersion;
        this.parentType = parentType;
        this.parentOf = parentOf;
        this.find = (t, value) -> {
            try {
                Versioned<M> v = t.getVersioned(key.apply(value));
                return Optional.of(this.metadata.withVersion(v.model(), v.version()));
            } catch (OliviaDbException | org.springframework.dao.DataRetrievalFailureException failure) {
                if (isNotFound(failure)) {
                    return Optional.empty();
                }
                throw failure;
            }
        };
        this.get = (db, value) -> db.get(key.apply(value));
        this.findMany = (t, values) -> t.getAll(values.stream().map(key).toList());
        this.list = t -> {
            throw new UnsupportedOperationException(modelType.getSimpleName()
                    + " is a child type: it is listed under its parent (findAllByParent), not as a whole");
        };
        this.listUnder = (t, parent) -> t.listing(collection.apply(parentType.cast(parent)));
        this.grantUnder = parent -> collection.apply(parentType.cast(parent)).grantLimit();
        this.put = (t, model) -> {
            throw refused(modelType, "save of an existing entity", "the profile's update grant");
        };
        this.insertUnder = (t, parent, model) -> {
            Assert.notNull(parent, "parent must not be null");
            if (children == null) {
                refuseUnwrittenChildren(modelType, model);
            }
            insertInto(t, collection.apply(parentType.cast(parent)), newNode.apply(model));
            if (children != null) {
                children.accept(t, model);
            }
        };
        this.insert = (t, model) -> insertUnder.accept(t, extractParent(model, id, parentOf), model);
        this.delete = (t, value) -> {
            throw refused(modelType, "delete", "the profile's delete grant");
        };
        this.maxPageSize = 1000;
    }

    /**
     * A mapping for a child type: the id is a composite (the parent's id and the child's key), the
     * collection is the one under that parent, and the repository is a {@link ChildRepository}.
     * It reads ({@code get}, {@code list}) and inserts; an update or a delete is refused with an
     * {@link UnsupportedOperationException} naming the grant, until {@link #withDelete} binds
     * the delete the profile grants (OliviaDB/oliviadb#327).
     *
     * @param parentType the parent id's type: the argument of the repository's {@code findAllByParent}
     * @param parentOf the parent part of an id (an id whose parent is not the one listed is never read)
     */
    public static <
                    M,
                    ID,
                    PID,
                    N,
                    P extends CanGet & NodePath<M>,
                    C extends CanList & com.oliviadb.client.dsl.CanInsert & CollPath<M, N>>
            AggregateMapping<M, ID> child(
                    Class<M> modelType,
                    Class<ID> idType,
                    Class<PID> parentType,
                    String keyProperty,
                    Function<M, ID> id,
                    Function<ID, PID> parentOf,
                    Function<ID, P> key,
                    Function<PID, C> collection,
                    Function<M, N> newNode) {
        return new AggregateMapping<>(
                modelType, idType, parentType, keyProperty, id, parentOf, key, collection, newNode);
    }

    /** Bind the delete of a node the profile grants (a child mapping, or a read-only or append-only one). */
    public <D extends CanDelete & NodePath<M>> AggregateMapping<M, ID> withDelete(Function<ID, D> key) {
        Assert.notNull(key, "delete key must not be null");
        delete = (t, value) -> t.deleteIfExists(key.apply(value));
        return this;
    }

    private <PID> PID extractParent(M model, Function<M, ID> idFn, Function<ID, PID> parentFn) {
        ID modelId;
        PID parent;
        try {
            modelId = idFn.apply(model);
            parent = modelId == null ? null : parentFn.apply(modelId);
        } catch (NullPointerException e) {
            throw noParent(modelType, e);
        }
        if (parent == null) {
            throw noParent(modelType, null);
        }
        return parent;
    }

    private static IllegalArgumentException noParent(Class<?> type, NullPointerException cause) {
        return new IllegalArgumentException(
                type.getSimpleName()
                        + " has no parent (a model built in code has no path); pass the parent with"
                        + " insert(parent, entity) or insertAll(parent, entities)",
                cause);
    }

    /** The fields a read shows that a write cannot send back: those the profile masks. */
    private static List<String> maskedFields(com.oliviadb.client.dsl.ModelType<?> type) {
        return type.fields().keySet().stream()
                .filter(f -> !type.writable().contains(f))
                .toList();
    }

    private static UnsupportedOperationException refusedMasked(Class<?> type, String operation, List<String> masked) {
        return new UnsupportedOperationException(type.getSimpleName() + ": " + operation
                + " is not available: the profile shows " + String.join(", ", masked)
                + " only masked, and a masked value cannot be saved back, so this repository is read-only. To change"
                + " the other fields, update them with AggregateTemplate.update(path, patch), under the profile's"
                + " update grant");
    }

    private static UnsupportedOperationException refused(Class<?> type, String operation, String grant) {
        return new UnsupportedOperationException(type.getSimpleName() + ": " + operation
                + " is not available: this repository was bound without " + grant
                + " (a read-only or append-only mapping; generated code is one where codegen --spring said why:"
                + " a grant the profile lacks, or reads and inserts that differ), so it is refused here");
    }

    /**
     * A mapping for a profile that reads only ({@code get} and {@code list}): the reads, derived
     * queries and scrolling work, and every write ({@code save}, {@code delete}) is refused with an
     * {@link UnsupportedOperationException} that names the missing grant, not with a 403 at
     * run time (OliviaDB/oliviadb#253, #327).
     */
    public static <M, ID, N, P extends CanGet & NodePath<M>, C extends CanList & CollPath<M, N>>
            AggregateMapping<M, ID> readOnly(
                    Class<M> modelType,
                    Class<ID> idType,
                    String keyProperty,
                    Function<M, ID> id,
                    Function<ID, P> key,
                    C all) {
        return new AggregateMapping<>(
                modelType, idType, keyProperty, id, key, all, null, "the profile's insert and update grants");
    }

    /**
     * A mapping for a profile that reads and inserts ({@code get}, {@code list}, {@code insert}),
     * as an append-only aggregate does: {@code save} of a new entity inserts it (an existing key
     * is a {@code DuplicateKeyException}), and an update or delete is refused with an {@link
     * UnsupportedOperationException} that names the missing grant (OliviaDB/oliviadb#253, #327).
     */
    public static <
                    M,
                    ID,
                    N,
                    P extends CanGet & NodePath<M>,
                    C extends CanList & com.oliviadb.client.dsl.CanInsert & CollPath<M, N>>
            AggregateMapping<M, ID> appendOnly(
                    Class<M> modelType,
                    Class<ID> idType,
                    String keyProperty,
                    Function<M, ID> id,
                    Function<ID, P> key,
                    C all,
                    Function<M, N> newNode) {
        Assert.notNull(newNode, "newNode must not be null");
        return new AggregateMapping<>(
                modelType, idType, keyProperty, id, key, all, newNode, "the profile's update grant");
    }

    /**
     * A mapping for root CRUD. The generated profile needs get, list, insert, update of the
     * insert model's fields, and delete. The id function and new model must give the same key.
     */
    public static <
                    M,
                    ID,
                    N,
                    P extends CanGet & CanUpdate<?> & CanDelete & NodePath<M>,
                    C extends CanList & CanPut & CollPath<M, N>>
            AggregateMapping<M, ID> of(
                    Class<M> modelType,
                    Class<ID> idType,
                    String keyProperty,
                    Function<M, ID> id,
                    Function<ID, P> key,
                    C all,
                    Function<M, N> newNode) {
        return new AggregateMapping<>(modelType, idType, keyProperty, id, key, all, newNode);
    }

    /**
     * Insert the children a new entity holds, after its root, in the same transaction: the writer
     * inserts each child of the model under the root's path (generated code does this for every
     * child type the profile may insert). Without it, {@code save} of an entity that holds
     * children is refused, because the root insert alone would drop them silently
     * (OliviaDB/oliviadb#250).
     */
    public AggregateMapping<M, ID> withChildren(BiConsumer<AggregateTemplate<?>, M> writer) {
        Assert.notNull(writer, "children writer must not be null");
        children = writer;
        return this;
    }

    /**
     * Bind the tree read of a root ({@code CanTree}: the profile lets a root be read with its
     * subtree), which {@code findById(id, Fetch.tree())} uses (OliviaDB/oliviadb#327). Without
     * it a tree fetch is refused naming this, before anything is sent.
     */
    public <P extends com.oliviadb.client.dsl.CanTree & NodePath<M>> AggregateMapping<M, ID> withTree(
            Function<ID, P> key) {
        Assert.notNull(key, "tree key must not be null");
        treeGet = (db, value) -> db.get(key.apply(value));
        return this;
    }

    /**
     * Refuse, for a child type the profile cannot insert as it was read, a model that holds any
     * child of it: a root-only insert would drop them without a word.
     */
    public static void refuseChildren(String type, java.util.Collection<?> held) {
        if (!held.isEmpty()) {
            throw new org.springframework.dao.InvalidDataAccessApiUsageException(held.size() + " " + type
                    + " node(s) in the entity cannot be inserted: the profile has no plain insert for them (no insert"
                    + " grant, a key the server assigns, or fields that differ from the read). Insert them with the"
                    + " typed template, or save the entity without them.");
        }
    }

    private static void refuseUnwrittenChildren(Class<?> modelType, Object model) {
        if (!modelType.isRecord()) {
            return;
        }
        for (var component : modelType.getRecordComponents()) {
            if (component.getType() == com.oliviadb.client.dsl.Children.class) {
                try {
                    refuseChildren(modelType.getSimpleName() + "." + component.getName(), (java.util.Collection<?>)
                            component.getAccessor().invoke(model));
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            }
        }
    }

    /** Enable ranges over a scalar key. The comparator must match the server's key order. */
    public AggregateMapping<M, ID> withKeyRanges(Comparator<ID> order) {
        Assert.notNull(order, "key comparator must not be null");
        keyOrder = isNaturalOrder(order) && idType == String.class ? utf8Order() : order;
        return this;
    }

    /**
     * The server's order of text keys: UTF-8 bytes, which is the order of code points ({@code
     * String.compareTo} orders by UTF-16 units and puts U+10000 before U+E000, so a range read
     * with it is wrong or empty for keys above U+E000; OliviaDB/oliviadb#254).
     */
    @SuppressWarnings("unchecked")
    public static <T> Comparator<T> utf8Order() {
        return (Comparator<T>) UTF8_ORDER;
    }

    private static final Comparator<String> UTF8_ORDER = (a, b) -> {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            int ca = a.codePointAt(i);
            int cb = b.codePointAt(j);
            if (ca != cb) {
                return Integer.compare(ca, cb);
            }
            i += Character.charCount(ca);
            j += Character.charCount(cb);
        }
        return Boolean.compare(i < a.length(), j < b.length());
    };

    /**
     * The natural order of {@code String} is not the server's, and generated code written before
     * this was fixed passes it ({@code Comparator.naturalOrder()}): a text key then uses the
     * server's order instead of the one given.
     */
    private static boolean isNaturalOrder(Comparator<?> order) {
        return order == Comparator.naturalOrder();
    }

    /** Enable equality queries over the first component of a composite key (a server prefix). */
    public AggregateMapping<M, ID> withLeadingKeyPart(String property) {
        Assert.hasText(property, "leading key property must not be blank");
        Assert.isTrue(!keyProperty.equals(property), "the leading key part must not be the full id property");
        leadingKeyPart = property;
        return this;
    }

    /** Use a version explicitly carried by the model as a write condition; null means none. */
    public AggregateMapping<M, ID> withReadVersion(Function<M, Long> readVersion) {
        Assert.notNull(readVersion, "read-version accessor must not be null");
        version = readVersion;
        readVersionConfigured = true;
        return this;
    }

    /** Bind an equality query to a generated unique index that returns the root. */
    public <V> AggregateMapping<M, ID> withUniqueIndex(
            String property, Class<V> valueType, Function<V, Unique<M>> query) {
        return registerIndex(
                property,
                new Index<>(
                        true,
                        valueType,
                        (db, value) -> db.lookup(query.apply(valueType.cast(value)))
                                .send()
                                .map(hit -> List.of(root(hit)))
                                .orElseGet(List::of)));
    }

    /** Bind an equality query to a generated non-unique index that returns roots. */
    public <V> AggregateMapping<M, ID> withManyIndex(String property, Class<V> valueType, Function<V, Many<M>> query) {
        return registerIndex(
                property,
                new Index<>(
                        false,
                        valueType,
                        (db, value) -> db.lookup(query.apply(valueType.cast(value))).send().stream()
                                .map(AggregateMapping::root)
                                .toList()));
    }

    private AggregateMapping<M, ID> registerIndex(String property, Index<M> index) {
        Assert.hasText(property, "index property must not be blank");
        Assert.isTrue(indexes.putIfAbsent(property, index) == null, "duplicate index binding for " + property);
        return this;
    }

    /**
     * A 404 of the server, as the client raises it or as the template's Spring exception carries it
     * (OliviaDB/oliviadb#249: the template raises {@code DataRetrievalFailureException}).
     */
    static boolean isNotFound(RuntimeException failure) {
        Throwable t =
                failure instanceof org.springframework.dao.DataRetrievalFailureException ? failure.getCause() : failure;
        return t instanceof OliviaDbException e && e.status() == 404;
    }

    /**
     * The node at version {@code at} when the profile allows reads as of a version, and as it is now
     * when it does not (OliviaDB/oliviadb#252: a derived query needs no {@code as_of allowed}).
     */
    Optional<M> findAt(Db db, ID key, long at) {
        try {
            Versioned<M> v;
            try {
                v = get.apply(db, key).asOf(at).sendVersioned();
            } catch (OliviaDbException refused) {
                if (!refused.refusesAsOf()) {
                    throw refused;
                }
                v = get.apply(db, key).sendVersioned();
            }
            return Optional.of(metadata.withVersion(v.model(), v.version()));
        } catch (OliviaDbException failure) {
            if (failure.status() == 404) {
                return Optional.empty();
            }
            throw failure;
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void insertInto(AggregateTemplate<?> t, Object all, Object node) {
        t.insert((com.oliviadb.client.dsl.CollPath & com.oliviadb.client.dsl.CanInsert) all, node);
    }

    M applyVersion(M model, long nodeVersion) {
        return metadata.withVersion(model, nodeVersion);
    }

    Page<M> applyVersion(Page<M> page) {
        if (!metadata.hasVersion() || page.nodes().isEmpty()) {
            return page;
        }
        List<M> versioned = page.nodes().stream()
                .map(m -> metadata.withVersion(m, page.version()))
                .toList();
        return new Page<>(versioned, page.next(), page.version());
    }

    Stream<M> streamFollowing(Page<M> first) {
        if (first.next() == null) {
            return Stream.empty();
        }
        var iterator = new java.util.Iterator<M>() {
            private Page<M> page = first;
            private java.util.Iterator<M> current = List.<M>of().iterator();

            @Override
            public boolean hasNext() {
                while (!current.hasNext()) {
                    Optional<Page<M>> following = page == null ? Optional.empty() : page.following();
                    if (following.isEmpty()) {
                        return false;
                    }
                    page = following.get();
                    long v = page.version();
                    current = page.nodes().stream()
                            .map(m -> metadata.withVersion(m, v))
                            .iterator();
                    if (page.next() == null && !current.hasNext()) {
                        return false;
                    }
                }
                return true;
            }

            @Override
            public M next() {
                if (!hasNext()) {
                    throw new java.util.NoSuchElementException();
                }
                return current.next();
            }
        };
        return StreamSupport.stream(
                Spliterators.spliteratorUnknownSize(iterator, Spliterator.ORDERED | Spliterator.NONNULL), false);
    }

    Stream<M> streamVersioned(Db.ListReq<M> request) {
        if (!metadata.hasVersion()) {
            return request.stream();
        }
        var iterator = new java.util.Iterator<M>() {
            private Page<M> page;
            private boolean started;
            private java.util.Iterator<M> current = List.<M>of().iterator();

            @Override
            public boolean hasNext() {
                while (!current.hasNext()) {
                    if (!started) {
                        started = true;
                        page = request.send();
                    } else {
                        Optional<Page<M>> following = page == null ? Optional.empty() : page.following();
                        if (following.isEmpty()) {
                            return false;
                        }
                        page = following.get();
                    }
                    long v = page.version();
                    current = page.nodes().stream()
                            .map(m -> metadata.withVersion(m, v))
                            .iterator();
                    if (page.next() == null && !current.hasNext()) {
                        return false;
                    }
                }
                return true;
            }

            @Override
            public M next() {
                if (!hasNext()) {
                    throw new java.util.NoSuchElementException();
                }
                return current.next();
            }
        };
        return StreamSupport.stream(
                Spliterators.spliteratorUnknownSize(iterator, Spliterator.ORDERED | Spliterator.NONNULL), false);
    }

    private static <M> M root(LookupHit<M> hit) {
        if (hit.root() == null) {
            throw new IllegalStateException("aggregate repository lookup must include the root: " + hit.path());
        }
        return hit.root();
    }

    record Index<M>(boolean unique, Class<?> valueType, BiFunction<Db, Object, List<M>> lookup) {}
}
