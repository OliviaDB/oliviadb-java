// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.oliviadb.client.JsonTransport;
import com.oliviadb.client.NativeTransport;
import com.oliviadb.client.OliviaDbException;
import com.oliviadb.client.internal.Variants;
import com.oliviadb.client.schema.Case;
import com.oliviadb.client.schema.SchemaException;
import com.oliviadb.client.schema.UnknownCase;
import com.oliviadb.client.v2.KeyText;
import com.oliviadb.client.v2.Version;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The application's classes as the model of a deployed schema: repositories read, this handle writes, and {@link
 * #runTxn} decides on what it read. Calls block; where many wait, run them on virtual threads.
 *
 * <p>Over HTTP (or embedded) {@code open} compares the classes with the deployed schema. The native protocol has no
 * catalog: there a class is compared with a node's layout when the first node of the class is decoded, before any object
 * is built from it, and a write relies on the server's refusal of a field it does not have or a value of the wrong type.
 *
 * {@snippet :
 * import com.oliviadb.client.OliviaDbClient;
 * import com.oliviadb.client.model.EntityDb;
 * import java.net.URI;
 * try (OliviaDbClient client = OliviaDbClient.builder(URI.create("https://localhost:8443"))
 *         .apiKey("dev-key")
 *         .build()) {
 *     EntityDb db = EntityDb.open(client, "app", 1);
 *     System.out.println(db);
 * }
 * }
 */
public final class EntityDb {
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;
    private static final int BATCH = 100;
    private static final int RESENDS = 3;
    private static final SecureRandom RANDOM = new SecureRandom();

    final Link link;
    private final Map<Class<?>, Info> infos = new LinkedHashMap<>();
    private static final System.Logger LOG = System.getLogger("com.oliviadb.client.model");

    /** Over native: the class and layout pairs already compared. */
    private final Map<String, Boolean> compared = new ConcurrentHashMap<>();

    private final boolean compareLayouts;
    private volatile Supplier<Optional<Tx>> joined = Optional::empty;
    /** False once the server refused a key the SDK made: its profile keeps no results. */
    private volatile boolean keyed = true;

    /** {@code aggregate/type} to the type as the data catalog shows it to this key (sdk-model.md 1.4). */
    private final Map<String, JsonNode> types = new HashMap<>();

    private EntityDb(Link link, boolean compareLayouts, Class<?>[] classes) {
        this.link = link;
        this.compareLayouts = compareLayouts;
        for (Class<?> c : classes) {
            if (Info.baseOf(c) == c && !isCaseClass(c)) {
                Info node = new Info(c, null);
                infos.put(c, node);
                if (node.disc != null) {
                    cases(node);
                }
            }
        }
        for (Class<?> c : classes) {
            if (isCaseClass(c) && !infos.containsKey(c)) {
                throw new IllegalArgumentException(c.getSimpleName() + " is a case: give its sealed type to open");
            }
        }
        for (Class<?> c : classes) {
            Class<?> base = Info.baseOf(c);
            if (base != c) {
                Info of = infos.get(base);
                if (of == null) {
                    throw new IllegalArgumentException(c.getSimpleName() + " is a projection of " + base.getSimpleName()
                            + ": give that class too");
                }
                infos.put(c, new Info(c, of));
            }
        }
        for (Info i : infos.values()) {
            if (i.parent != null && !infos.containsKey(i.parent)) {
                throw new IllegalArgumentException(
                        i.cls.getSimpleName() + ": give its parent " + i.parent.getSimpleName() + " to open too");
            }
            for (Info.Collection c : i.children.values()) {
                Info child = infos.get(c.child());
                if (child == null || child.parent != i.base) {
                    throw new IllegalArgumentException(i.cls.getSimpleName() + "." + c.name() + ": "
                            + c.child().getSimpleName() + " is not a child class given to open");
                }
            }
        }
    }

    private static boolean isCaseClass(Class<?> c) {
        return c.getAnnotationsByType(Case.class).length > 0 || c.isAnnotationPresent(UnknownCase.class);
    }

    private void cases(Info node) {
        for (Class<?> c : Variants.cases(node.cls)) {
            Info info = Info.ofCase(c, node);
            infos.put(c, info);
            info.members.forEach(m -> node.cases.put(m, info));
        }
        Class<?> unknown = Variants.unknown(node.cls);
        if (unknown != null) {
            node.fallback = Info.ofCase(unknown, node);
            infos.put(unknown, node.fallback);
        }
    }

    /**
     * Opens the model over HTTP or in process, and checks that the server has what the model needs, that the classes
     * fit the deployed schema and what the key's profile reads and writes: a class with a field that the profile
     * neither reads nor writes, or one that cannot hold the mask the profile shows, is a {@link SchemaException}. A
     * class that has a projection among {@code classes} is checked when it is first used.
     */
    public static EntityDb open(JsonTransport client, String schema, int version, Class<?>... classes) {
        EntityDb db = new EntityDb(Link.over(client), false, classes);
        db.checkServer(client, schema, version);
        return db;
    }

    /** Opens the model over the native protocol; see the class comment for what is checked when. */
    public static EntityDb open(NativeTransport client, String schema, int version, Class<?>... classes) {
        Objects.requireNonNull(schema);
        List<String> features = List.of();
        try {
            features = checkCapabilities(client.count(false, "/v1/capabilities", Map.of()));
        } catch (UnsupportedOperationException ownTransport) {
            // A transport of the application's own that reads no JSON answers: the server's refusals remain.
        }
        EntityDb db = new EntityDb(Link.over(client), true, classes);
        if (!features.contains("catalog.native")) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "EntityDb.open: the classes are not checked against the data catalog: the server has no"
                            + " capability catalog.native");
            return db;
        }
        boolean saysFields = features.contains("catalog.fields");
        db.checkCatalog(() -> client.catalog().body, schema, version, saysFields, false);
        return db;
    }

    private void checkServer(JsonTransport client, String schema, int version) {
        List<String> features = checkCapabilities(client.request("GET", "/v1/capabilities", null));
        checkCatalog(
                () -> client.request("GET", "/v1/data/catalog", null),
                schema,
                version,
                features.contains("catalog.fields"),
                true);
    }

    private void checkCatalog(
            Supplier<JsonNode> read, String schema, int version, boolean saysFields, boolean layoutsNow) {
        JsonNode catalog;
        try {
            catalog = read.get();
        } catch (OliviaDbException e) {
            if (e.status() != 403) {
                throw e;
            }
            LOG.log(
                    System.Logger.Level.WARNING,
                    "EntityDb.open: the classes are not checked: the key may not read the data catalog ("
                            + e.getMessage() + ")");
            return;
        }
        JsonNode deployed = catalog.path("schema");
        if (!deployed.path("name").asText().equals(schema)
                || deployed.path("version").asInt() != version) {
            throw new SchemaException(
                    "the server serves schema " + deployed.path("name").asText() + " version "
                            + deployed.path("version").asInt() + ", not " + schema + " version " + version);
        }
        Map<String, String> layouts = new HashMap<>();
        catalog.path("aggregates")
                .forEach(a -> a.path("types").forEach(t -> {
                    String type = a.path("name").asText() + "/" + t.path("name").asText();
                    layouts.put(type, t.path("layout").asText());
                    if (saysFields) {
                        types.put(type, t);
                    }
                }));
        if (saysFields) {
            keyed = catalog.has("idempotency_keep");
            for (Info info : infos.values()) {
                // A class that has a projection is the way such a key reads the node: the class itself is
                // checked when it is used, so that the projection still opens.
                if (!info.projection && infos.values().stream().anyMatch(i -> i.projection && i.base == info.cls)) {
                    info.pending = true;
                } else {
                    checkRights(info);
                }
            }
        } else {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "EntityDb.open: the fields are not checked against the key's profile: the server has no capability"
                            + " catalog.fields");
        }
        if (!layoutsNow) {
            return;
        }
        for (Info info : infos.values()) {
            String type = typeOf(info);
            String layout = layouts.get(type);
            JsonNode entry = types.get(type);
            // The catalog lists what the profile reads; the layout of a type it only writes is not the key's.
            if (layout != null && (entry == null || entry.has("fields"))) {
                compare(info, layout);
            }
        }
    }

    /** The type as the data catalog names it: the aggregate and the type. */
    private static String typeOf(Info info) {
        String[] parts = info.path.split("/");
        return parts[0] + "/" + parts[parts.length - 1];
    }

    /** What the key's profile reads and writes of the class (sdk-model.md 1.4). */
    private void checkRights(Info info) {
        JsonNode entry = types.get(typeOf(info));
        if (entry == null) {
            return; // the profile does not have the type: the server answers each call
        }
        info.rows = entry.path("rows").asBoolean();
        if (!entry.has("fields")) {
            return; // the profile only writes the type: the server refuses what no grant names
        }
        List<String> known = names(entry.path("fields"));
        known.addAll(names(entry.path("writable")));
        List<String> wrong = new ArrayList<>();
        if (info.disc != null
                && info.root == null
                && (!known.contains(info.disc) || names(entry.path("masked")).contains(info.disc))) {
            wrong.add(info.cls.getSimpleName() + "." + info.disc
                    + ": this key's profile does not show the discriminator, so no case can be chosen");
        }
        for (Info.Prop p : info.props.values()) {
            if (!known.contains(p.name())) {
                wrong.add(info.cls.getSimpleName() + "." + p.name()
                        + ": this key's profile does not show it, or the schema does not have it");
            }
        }
        if (wrong.isEmpty()) {
            List<String> masked = names(entry.path("masked"));
            for (Info.Prop p : info.props.values()) {
                List<String> kinds = Codecs.kinds(p.type());
                if (masked.contains(p.name()) && !kinds.isEmpty() && !kinds.contains("string")) {
                    wrong.add(info.cls.getSimpleName() + "." + p.name() + ": this key's profile shows it masked and "
                            + p.type().getSimpleName() + " cannot hold the mask");
                }
            }
        }
        if (!wrong.isEmpty()) {
            throw new SchemaException(String.join("; ", wrong));
        }
    }

    private static List<String> names(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asText()));
        return out;
    }

    private static List<String> checkCapabilities(JsonNode capabilities) {
        List<String> features = new ArrayList<>();
        capabilities.path("features").forEach(f -> features.add(f.asText()));
        List<String> missing = new ArrayList<>(List.of("txn.returning", "read.fetch", "txn.idempotency-lookup"));
        missing.removeAll(features);
        if (!missing.isEmpty()) {
            throw new IllegalStateException("the model needs a server with " + String.join(", ", missing));
        }
        return features;
    }

    /** Every field of the class is in the layout with a type its Java type holds. */
    private void compare(Info info, String layout) {
        List<String[]> deployed = link.layout(layout);
        if (deployed == null) {
            return;
        }
        Map<String, String> types = new HashMap<>();
        deployed.forEach(f -> types.put(f[1], f[2]));
        List<String> wrong = new ArrayList<>();
        for (Info.Prop p : info.props.values()) {
            if (p.key() || info.ofCaseOnly(p.name())) {
                continue;
            }
            String type = types.get(p.name());
            if (type == null && types.containsKey("")) {
                continue; // the server names no field that the profile does not show
            }
            if (type == null) {
                wrong.add(info.path + "." + p.name() + " is not in the deployed schema");
                continue;
            }
            List<String> kinds = Codecs.kinds(p.type());
            // A scalar type is its schema text; an enum or a reference is a JSON object named by what it is.
            String kind = type.startsWith("{\"enum\"")
                    ? "enum"
                    : type.startsWith("{") && type.contains("\"ref\":") ? "ref" : type.split("[( ]", 2)[0];
            if (!kinds.isEmpty() && !kinds.contains(kind)) {
                wrong.add(info.path + "." + p.name() + " is " + type + " on the server, "
                        + p.type().getSimpleName() + " in the class");
            }
        }
        if (!wrong.isEmpty()) {
            throw new SchemaException(String.join("; ", wrong));
        }
    }

    Info info(Class<?> type) {
        Info i = infos.get(type);
        if (i == null) {
            throw new IllegalArgumentException(type.getSimpleName() + " was not given to EntityDb.open");
        }
        if (i.pending) {
            checkRights(i);
            i.pending = false;
        }
        return i;
    }

    /** Returns a typed {@link Repository} for reading and listing nodes of {@code type}. */
    public <T> Repository<T> repository(Class<T> type) {
        return new Repository<>(this, type);
    }

    /** The address of a root node: one argument for each key part. */
    public <T> Address<T> ref(Class<T> type, Object... key) {
        Info i = info(type);
        if (i.parent != null) {
            throw new IllegalArgumentException(
                    type.getSimpleName() + " is a child: db.ref(Root.class, key).child(...)");
        }
        return new Address<>(this, i, i.keyValues(key), null);
    }

    // ---- a transaction a framework holds ----

    /**
     * A transaction the caller ends with {@link Tx#commit()} or {@link Tx#rollback()}: one attempt, no rerun. For a
     * framework's transaction manager; an application uses {@link #runTxn}.
     */
    public Tx begin() {
        return new Tx(this, true);
    }

    /**
     * While {@code current} gives a transaction, this handle's writes are queued into it and the repositories' reads
     * are its reads.
     */
    public void joining(Supplier<Optional<Tx>> current) {
        this.joined = Objects.requireNonNull(current);
    }

    /** The transaction that the calls of this handle join now, if any. */
    public Optional<Tx> current() {
        return joined.get().filter(tx -> tx.db == this);
    }

    // ---- addresses of what is read or named ----

    /** The address of an {@code At}, for the type the caller reads with. */
    @SuppressWarnings("unchecked")
    <T> Address<T> resolve(At<T> at) {
        if (at instanceof Address<T> a) {
            if (a.db != this) {
                throw new IllegalArgumentException("the address is of another EntityDb");
            }
            return a;
        }
        Ref<T> ref = (Ref<T>) at;
        return (Address<T>) fromKeys(info(ref.target), ref.keys.split("/", -1), 0);
    }

    private Address<?> fromKeys(Info info, String[] levels, int depth) {
        int above = 0;
        for (Class<?> p = info.parent; p != null; p = info(p).parent) {
            above++;
        }
        if (levels.length != above + 1) {
            throw new IllegalArgumentException("this reference does not name a " + info.cls.getSimpleName());
        }
        Address<?> parent = info.parent == null
                ? null
                : fromKeys(info(info.parent), java.util.Arrays.copyOf(levels, levels.length - 1), depth);
        return levelOf(info, levels[levels.length - 1], parent);
    }

    /** One level of a path or of a reference: {@code key}, {@code key~ordinal} or {@code ~ordinal}. */
    private Address<?> levelOf(Info info, String level, Address<?> parent) {
        int tilde = level.indexOf('~');
        String keys = tilde < 0 ? level : level.substring(0, tilde);
        String twin = tilde < 0 ? null : level.substring(tilde + 1);
        return new Address<>(this, info, keysOf(info, keys), parent, twin);
    }

    private List<Object> keysOf(Info info, String level) {
        String[] texts = info.keys.isEmpty() && level.isEmpty() ? new String[0] : level.split(",", -1);
        if (texts.length != info.keys.size()) {
            throw new IllegalArgumentException(level + " is not a key of " + info.cls.getSimpleName());
        }
        Object[] parts = new Object[texts.length];
        for (int i = 0; i < texts.length; i++) {
            Info.Prop p = info.keys.get(i);
            String text = KeyText.decodePart(texts[i]);
            parts[i] = p.decode()
                    .apply(
                            Codecs.isInteger(p.type())
                                    ? JSON.numberNode(new java.math.BigInteger(text))
                                    : JSON.textNode(text));
        }
        return List.of(parts);
    }

    /** The address of a canonical node path, or null when its types are not of this model. */
    Address<?> addressOf(String path) {
        String[] seg = path.split("/");
        Address<?> at = null;
        String type = "";
        for (int i = 0; i + 1 < seg.length; i += 2) {
            type = type.isEmpty() ? seg[i] : type + "/" + seg[i];
            Info found = null;
            for (Info candidate : infos.values()) {
                if (!candidate.projection && candidate.root == null && candidate.path.equals(type)) {
                    found = candidate;
                }
            }
            if (found == null) {
                return null;
            }
            at = levelOf(found, seg[i + 1], at);
        }
        return at;
    }

    /** The address of an entity that was read or inserted, or an address itself. */
    Address<?> target(Object target) {
        if (target instanceof Address<?> a) {
            return resolve(a);
        }
        if (target instanceof Ref<?> r) {
            return resolve(r);
        }
        State s = state(target);
        if (s == null) {
            throw new StaleEntityException(
                    "this object was not read or inserted by this EntityDb: name the node by an address");
        }
        return s.address;
    }

    State state(Object entity) {
        State s = Tracking.get(entity);
        return s != null && s.db == this ? s : null;
    }

    // ---- building ----

    /** An object of a node's JSON, tracked at {@code version}. */
    Object build(Info of, Address<?> address, JsonNode node, String version, Tx txn) {
        JsonNode fields = node.has("fields") ? node.get("fields") : node.path("values");
        Info info = concrete(of, fields, address);
        if (compareLayouts) {
            String layout = node.path("layout").asText("");
            if (!layout.isEmpty() && !compared.containsKey(info.cls.getName() + " " + layout)) {
                compare(info, layout);
                compared.put(info.cls.getName() + " " + layout, true);
            }
        }
        Map<String, Object> values = values(info, address, fields);
        Map<String, Children<?>> fetched = new HashMap<>();
        Version at = version.isEmpty() ? null : Version.parse(version);
        for (Info.Collection c : info.children.values()) {
            fetched.put(c.name(), children(info(c.child()), address, node, version, txn));
        }
        Object o = info.build(values, at, fetched);
        State s = new State(this, address, at, txn);
        s.loaded = snapshot(info, o);
        s.member = info.disc == null ? null : fields.path(info.disc).asText();
        Tracking.put(o, s);
        if (txn != null) {
            txn.built(o);
        }
        return o;
    }

    /** The class a node is built as: of a type with cases, the case its discriminator names (1.5). */
    Info concrete(Info info, JsonNode fields, Address<?> address) {
        Info node = info.node();
        if (info.projection || node.disc == null) {
            return info;
        }
        JsonNode member = fields.get(node.disc);
        if (member == null || member.isNull()) {
            throw new com.oliviadb.client.dsl.DecodeException(
                    address + ": the answer does not give " + node.disc + ", so the node has no class");
        }
        Info found = node.cases.getOrDefault(member.asText(), node.fallback);
        if (found == null) {
            throw new com.oliviadb.client.dsl.DecodeException(address + ": " + node.name + "." + node.disc + " is "
                    + member.asText() + ", which has no @Case class and the type no @UnknownCase");
        }
        return info(found.cls);
    }

    /** The values of the members: the keys from the address, the fields from the answer. */
    private static Map<String, Object> values(Info info, Address<?> address, JsonNode fields) {
        Map<String, Object> out = new HashMap<>();
        for (Info.Prop p : info.props.values()) {
            if (p.key()) {
                for (int i = 0; i < info.keys.size(); i++) {
                    if (info.keys.get(i).name().equals(p.name())) {
                        out.put(p.name(), address.keys.get(i));
                    }
                }
                continue;
            }
            JsonNode v = fields.get(p.name());
            // No member at all: the profile does not show the field. A record cannot say "not loaded".
            if (v == null) {
                throw new com.oliviadb.client.dsl.DecodeException(address + ": the answer does not give " + p.name()
                        + ", which " + info.cls.getSimpleName() + " declares");
            }
            if (v.isNull()) {
                if (!p.optional()) {
                    throw new com.oliviadb.client.dsl.DecodeException(address + ": the answer has no " + p.name()
                            + ", which " + info.cls.getSimpleName() + " declares as required");
                }
                out.put(p.name(), null);
            } else {
                out.put(p.name(), p.decode().apply(v));
            }
        }
        return out;
    }

    /** The canonical wire values of the fields of an object. */
    static Map<String, JsonNode> snapshot(Info info, Object entity) {
        Map<String, JsonNode> out = new LinkedHashMap<>();
        for (Info.Prop p : info.props.values()) {
            if (!p.key()) {
                out.put(p.name(), Codecs.named(info, p.name(), p.of(entity), Codecs::canonical));
            }
        }
        return out;
    }

    private Children<?> children(Info child, Address<?> parent, JsonNode node, String version, Tx txn) {
        String type = child.name;
        JsonNode given = node.path("children").get(type);
        if (given == null) {
            return Children.notLoaded();
        }
        String listing = parent.path + "/" + type;
        JsonNode cut = node.path("next").get(listing);
        List<Object> items = new ArrayList<>();
        for (JsonNode n : given) {
            items.add(build(child, childAddress(child, parent, n), n, version, txn));
        }
        return new Children<>(items, () -> {
            if (cut == null) {
                return items.iterator();
            }
            // Cut: the given ones, then pages of the listing at the same version.
            // The cursor carries the version: the pages are of it where the profile allows as_of.
            String after = cut.asText();
            Listing<Object> rest = new Listing<>(this, child, parent, null);
            if (!after.isEmpty()) {
                rest = rest.after(rest.cursorAt(version, after));
            }
            var pages = rest;
            var more = after.isEmpty() ? pages.stream().skip(items.size()) : pages.stream();
            return java.util.stream.Stream.concat(items.stream(), more).iterator();
        });
    }

    Address<?> childAddress(Info info, Address<?> parent, JsonNode node) {
        Object[] parts = new Object[info.keys.size()];
        for (int i = 0; i < parts.length; i++) {
            Info.Prop p = info.keys.get(i);
            parts[i] = p.decode().apply(node.path("key").path(p.name()));
        }
        return new Address<>(
                this, info, List.of(parts), parent, node.path("key").path("~").asText(null));
    }

    // ---- reads ----

    String fetchOf(Info info, Field<?, ?>[] fetch) {
        List<String> types = new ArrayList<>();
        for (Field<?, ?> f : fetch) {
            Info of = info.isCase(f.owner()) ? info(f.owner()) : info;
            Info.Collection c = of.children.get(f.name());
            if (f.owner() != of.cls || c == null) {
                throw new IllegalArgumentException(f + " is not a child collection of " + info.cls.getSimpleName());
            }
            types.add(info(c.child()).name);
        }
        return String.join(",", types);
    }

    /** One node by its route, or empty when there is none. */
    Optional<Object> read(Address<?> a, Field<?, ?>[] fetch) {
        Map<String, String> params = fetch.length == 0 ? Map.of() : Map.of("fetch", fetchOf(a.info, fetch));
        JsonNode node;
        try {
            node = link.node(a.path, params);
        } catch (OliviaDbException.NotFoundException e) {
            return Optional.empty();
        }
        return Optional.of(build(a.info, a, node, node.path("version").asText(""), null));
    }

    /** What a read that had to find the node raises. */
    RuntimeException missing(Address<?> a, OliviaDbException cause) {
        OliviaDbException e = cause != null
                ? cause
                : OliviaDbException.of(
                        404,
                        JSON.objectNode()
                                .put("type", "https://olivia-db.com/problems/not-found")
                                .put("detail", a.path + ": not found")
                                .put("path", a.path)
                                .put("retryable", false));
        if (a.info.rows && e.problem() instanceof ObjectNode problem) {
            ObjectNode named = problem.deepCopy();
            named.put("detail", e.detail() + "; the node may be hidden by the profile's row rules");
            e = OliviaDbException.of(e.status(), named);
        }
        return a.info.notFound == null
                ? e
                : declared(a.info.notFound, new Refusal(Refusal.Kind.NOT_FOUND, a, null, null, e));
    }

    static RuntimeException declared(Class<? extends RuntimeException> type, Refusal refusal) {
        return (RuntimeException) Reflect.create(Info.exception(type), refusal);
    }

    /** The answers of {@code batchGet} for these paths, in their order, and the version they share. */
    List<JsonNode> batch(List<String> paths, String[] version) {
        ObjectNode body = JSON.objectNode();
        ArrayNode list = body.putArray("paths");
        paths.forEach(list::add);
        JsonNode answer = link.batchGet(body);
        JsonNode results = answer.path("results");
        if (results.size() != paths.size()) {
            throw new com.oliviadb.client.dsl.DecodeException("batchGet: " + results.size() + " results");
        }
        version[0] = answer.path("version").asText("");
        List<JsonNode> out = new ArrayList<>();
        for (JsonNode r : results) {
            int status = r.path("status").asInt();
            if (status != 200 && status != 404) {
                throw OliviaDbException.of(status, r.path("error"));
            }
            out.add(r);
        }
        return out;
    }

    List<Object> getAll(List<Address<?>> addresses) {
        List<Object> out = new ArrayList<>(addresses.size());
        for (int from = 0; from < addresses.size(); from += BATCH) {
            List<Address<?>> chunk = addresses.subList(from, Math.min(from + BATCH, addresses.size()));
            String[] version = new String[1];
            List<JsonNode> results = batch(chunk.stream().map(a -> a.path).toList(), version);
            for (int i = 0; i < chunk.size(); i++) {
                Address<?> a = chunk.get(i);
                JsonNode r = results.get(i);
                if (r.path("status").asInt() == 404) {
                    throw missing(a, OliviaDbException.of(404, r.path("error")));
                }
                out.add(build(a.info, a, r.path("node"), version[0], null));
            }
        }
        return out;
    }

    // ---- what a write is ----

    private Info writable(Object entity) {
        Info i = info(entity.getClass());
        if (i.projection) {
            throw new IllegalArgumentException(i.cls.getSimpleName() + " is a projection: it is read only");
        }
        return i;
    }

    private static ObjectNode op(String op, String path) {
        return JSON.objectNode().put("op", op).put("path", path);
    }

    /** The case of an object of a case class of one or more members. */
    private static String member(Info info, Object entity) {
        Info.Prop p = info.props.get(info.disc);
        Object held = p == null ? null : p.of(entity);
        if (held == null && info.members.size() == 1) {
            return info.members.get(0);
        }
        String member = held == null ? null : Codecs.wire(held).asText();
        if (!info.members.contains(member)) {
            throw new IllegalArgumentException(
                    info.cls.getSimpleName() + "." + info.disc + ": " + member + " is not one of " + info.members);
        }
        return member;
    }

    /**
     * A child's path names each node above it: one that may share its key, or has none, by the ordinal the server gave
     * it, which an insert not yet committed does not have.
     */
    private static void needOrdinals(Address<?> address) {
        for (Address<?> a = address; a != null; a = a.parent) {
            if (!a.info.twins() || a.twin != null) {
                continue;
            }
            String name = a.info.name;
            throw new IllegalStateException(a.path + ": " + name + " is not unique, so which " + name
                    + " this is, is known only from the server: a child cannot be inserted below one inserted in the"
                    + " same transaction; "
                    + (a.info.keys.isEmpty() ? "" : "mark " + name + " unique if its key identifies it, or ")
                    + "insert the child after the transaction has committed");
        }
    }

    Op insert(Address<?> parent, Object entity) {
        Info info = writable(entity);
        if (info.disc != null && info.members.isEmpty()) {
            throw new IllegalArgumentException(info.cls.getSimpleName() + ": a new node is of one of its case classes");
        }
        if ((info.parent == null) != (parent == null) || parent != null && info.parent != parent.info.base) {
            throw new IllegalArgumentException(
                    info.parent == null
                            ? info.cls.getSimpleName() + " is a root: insert(entity)"
                            : info.cls.getSimpleName() + " is inserted under a " + info.parent.getSimpleName());
        }
        needOrdinals(parent);
        List<Object> keys = new ArrayList<>();
        boolean assigned = false;
        for (Info.Prop p : info.keys) {
            Object v = p.of(entity);
            if (v == null) {
                if (p != info.keys.get(info.keys.size() - 1)) {
                    throw new IllegalArgumentException(info.cls.getSimpleName() + "." + p.name() + " has no value");
                }
                assigned = true;
            } else {
                keys.add(v);
            }
        }
        Address<?> address = assigned ? null : new Address<>(this, info, keys, parent);
        String path = address != null
                ? address.path
                : (parent == null ? "" : parent.path + "/")
                        + info.name
                        + "/"
                        + (keys.isEmpty() ? "" : Codecs.keyText(keys) + ",")
                        + "+";
        ObjectNode json = op("insert", path);
        ObjectNode fields = json.putObject("fields");
        for (Info.Prop p : info.props.values()) {
            Object v = p.key() || p.name().equals(info.disc) ? null : p.of(entity);
            if (v != null) {
                fields.set(p.name(), Codecs.named(info, p.name(), v, Codecs::wire));
            }
        }
        if (info.disc != null) {
            fields.put(info.disc, member(info, entity));
        }
        json.put("returning", true);
        Op o = new Op(Op.Kind.INSERT, json, info, address);
        o.entity = entity;
        // A key the server assigns is asked for in a transaction only (spec schema.md 4.11).
        o.direct = !assigned;
        return o;
    }

    /** The state of an object a write starts from. */
    State loaded(Object entity) {
        State s = state(entity);
        if (s == null) {
            throw new StaleEntityException("this object was not read or inserted by this EntityDb: read it first");
        }
        if (s.stale) {
            throw new StaleEntityException(s.address + ": this object's values are not the server's: read it again");
        }
        return s;
    }

    /** The fields of {@code now} that differ from what {@code s} loaded. */
    private static Map<String, Object> changed(Info info, State s, Object now) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Info.Prop p : info.props.values()) {
            if (!p.key()
                    && !Codecs.named(info, p.name(), p.of(now), Codecs::canonical)
                            .equals(s.loaded.get(p.name()))) {
                out.put(p.name(), p.of(now));
            }
        }
        return out;
    }

    /**
     * What {@code save}, {@code update} and their by-field forms change: empty fields for no change. {@code after} is
     * {@code before} for a save.
     */
    Change change(Object before, Object after, boolean update) {
        Info info = writable(before);
        if (!update && info.cls.isRecord()) {
            throw new IllegalArgumentException(
                    info.cls.getSimpleName() + " is a record: it cannot be saved, use update(before, after)");
        }
        State s = loaded(before);
        if (after.getClass() != before.getClass()) {
            throw new IllegalArgumentException("update takes two values of one class");
        }
        for (int i = 0; i < info.keys.size(); i++) {
            Info.Prop p = info.props.get(info.keys.get(i).name());
            if (p != null) {
                Object now = p.of(after);
                if (now == null || !Codecs.canonical(now).equals(Codecs.canonical(s.address.keys.get(i)))) {
                    throw new IllegalArgumentException(s.address + ": a key cannot be changed (" + p.name() + ")");
                }
            }
        }
        Map<String, Object> fields = changed(info, s, after);
        if (info.disc != null && fields.containsKey(info.disc)) {
            // A case class of one member may leave its discriminator unset.
            Object now = fields.remove(info.disc);
            if (now != null && !Codecs.wire(now).asText().equals(s.member)) {
                throw new IllegalArgumentException(
                        s.address + ": a save never changes the case: use changeCase(loaded, next)");
            }
        }
        return new Change(info, s, fields, before, after, update);
    }

    /**
     * One update that makes the node of {@code loaded} the case of {@code next} (1.5): the discriminator, every field
     * of the new case and the common fields that differ. The server drops what the old case had.
     */
    Op caseChange(Object loaded, Object next) {
        State s = loaded(loaded);
        Info old = info(loaded.getClass());
        Info info = writable(next);
        if (info.root == null || old.root != info.root || old.members.isEmpty() || info.members.isEmpty()) {
            throw new IllegalArgumentException("changeCase is between case classes of one type, not "
                    + old.cls.getSimpleName() + " to " + info.cls.getSimpleName());
        }
        ObjectNode json = op("update", s.address.path);
        ObjectNode fields = json.putObject("fields");
        for (Info.Prop p : info.props.values()) {
            Object v = p.of(next);
            if (p.name().equals(info.disc)) {
                continue;
            }
            if (p.key()) {
                for (int i = 0; i < info.keys.size(); i++) {
                    if (info.keys.get(i).name().equals(p.name())
                            && (v == null || !Codecs.canonical(v).equals(Codecs.canonical(s.address.keys.get(i))))) {
                        throw new IllegalArgumentException(
                                s.address + ": changeCase keeps the node's key (" + p.name() + ")");
                    }
                }
                continue;
            }
            boolean own = info.ofCaseOnly(p.name());
            if (v == null && !p.optional()) {
                if (own) {
                    throw new IllegalArgumentException(info.cls.getSimpleName() + "." + p.name() + " has no value");
                }
                continue;
            }
            if (own || !Codecs.named(info, p.name(), v, Codecs::canonical).equals(s.loaded.get(p.name()))) {
                fields.set(p.name(), v == null ? JSON.nullNode() : Codecs.named(info, p.name(), v, Codecs::wire));
            }
        }
        fields.put(info.disc, member(info, next));
        json.put("returning", true);
        Op o = new Op(Op.Kind.UPDATE, json, info, s.address);
        o.entity = next;
        o.old = loaded;
        return o;
    }

    record Change(Info info, State state, Map<String, Object> fields, Object before, Object after, boolean update) {
        Op guard() {
            ObjectNode json = EntityDb.op("unchanged", state.address.path).put("since", state.version.toString());
            return new Op(Op.Kind.CHECK, json, info, state.address);
        }

        /** The check of the loaded values of the changed fields. */
        Op check() {
            ObjectNode json = EntityDb.op("check", state.address.path);
            ObjectNode where = json.putObject("where");
            for (String name : fields.keySet()) {
                if (info.prop(name).type() == byte[].class) {
                    throw new IllegalArgumentException(info.cls.getSimpleName() + "." + name
                            + ": a check cannot compare bytes: use save or update");
                }
                where.putObject(name).set("eq", state.loaded.get(name));
            }
            Op o = new Op(Op.Kind.CHECK, json, info, state.address);
            o.byField = true;
            return o;
        }

        Op write() {
            ObjectNode json = EntityDb.op("update", state.address.path);
            ObjectNode set = json.putObject("fields");
            fields.forEach((k, v) -> set.set(k, Codecs.named(info, k, v, Codecs::wire)));
            json.put("returning", true);
            Op o = new Op(Op.Kind.UPDATE, json, info, state.address);
            o.entity = after;
            o.old = update ? before : null;
            return o;
        }
    }

    /** The receipt of a save or update with nothing to send. */
    static <T> void unchanged(Receipt<T> receipt, State s) {
        receipt.fill(s.version, Outcome.CHECKED, false, null);
    }

    Op deletion(Address<?> a, Object entity) {
        Op o = new Op(Op.Kind.DELETE, op("delete", a.path), a.info, a);
        o.entity = entity;
        o.direct = entity == null;
        return o;
    }

    Op guardOf(State s) {
        ObjectNode json = op("unchanged", s.address.path).put("since", s.version.toString());
        return new Op(Op.Kind.CHECK, json, s.address.info, s.address);
    }

    /** The class whose fields a write of {@code target} names: the object's case, else the field's. */
    private Info naming(Object target, Info node, Class<?> owner) {
        if (!(target instanceof At<?>) && node.disc != null) {
            return info(target.getClass());
        }
        return node.isCase(owner) ? info(owner) : node;
    }

    private static void own(Field<?, ?> f, Info info) {
        if (!info.owns(f) || info.prop(f.name()).key() || f.name().equals(info.disc)) {
            throw new IllegalArgumentException(f + " is not a field of " + info.cls.getSimpleName() + " to write");
        }
    }

    /** {@code increment} ({@code add}) or {@code set} of one field. */
    Op one(Object target, Field<?, ?> field, Object value, boolean add) {
        Address<?> a = target(target);
        Info info = naming(target, a.info, field.owner());
        own(field, info);
        Info.Prop p = info.prop(field.name());
        if (value == null && (add || !p.optional())) {
            throw new IllegalArgumentException(field + " needs a value");
        }
        ObjectNode json = op("update", a.path);
        json.putObject(add ? "add" : "fields").set(field.name(), Codecs.named(info, field.name(), value, Codecs::wire));
        json.put("returning", true);
        Op o = new Op(Op.Kind.UPDATE, json, info, a);
        o.entity = target instanceof At<?> ? null : target;
        return o;
    }

    Op check(Object target, Condition<?> condition, Class<? extends RuntimeException> raises) {
        Address<?> a = target(target);
        if (condition.owner() != a.info.cls && !a.info.isCase(condition.owner())) {
            throw new IllegalArgumentException(condition + " is not a condition on " + a.info.cls.getSimpleName());
        }
        ObjectNode json = op("check", a.path);
        json.set("where", condition.wire());
        Op o = new Op(Op.Kind.CHECK, json, a.info, a);
        if (raises != null) {
            Info.exception(raises);
            o.raises = raises;
        }
        return o;
    }

    Op require(Object target, Condition<?> condition) {
        Address<?> a = target(target);
        if (condition.owner() != a.info.cls && !a.info.isCase(condition.owner()) || condition.declaredName() == null) {
            throw new IllegalArgumentException("require names a declared condition of " + a.info.cls.getSimpleName()
                    + "; an ad-hoc one is a check");
        }
        ObjectNode json = op("update", a.path);
        json.putObject("fields");
        json.putArray("require").add(condition.declaredName());
        Op o = new Op(Op.Kind.REQUIRE, json, a.info, a);
        o.afterWrites = a.info.resultConditions.contains(condition.declaredName());
        return o;
    }

    // ---- sending ----

    private static String newKey() {
        byte[] b = new byte[16];
        RANDOM.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }

    /** Sends the operations as one request, again under the same key while its outcome is unknown. */
    private JsonNode submit(List<Op> ops, String key, boolean applications) {
        boolean alone = ops.size() == 1 && ops.get(0).direct;
        Op first = ops.get(0);
        ObjectNode body = JSON.objectNode();
        if (!alone) {
            ArrayNode list = body.putArray("ops");
            ops.forEach(o -> list.add(o.json));
            if (key != null) {
                body.put("idempotency_key", key);
            }
        } else if (first.kind == Op.Kind.INSERT) {
            body.set("fields", first.json.get("fields"));
            body.put("returning", true);
        }
        OliviaDbException.OutcomeUnknownException unknown = null;
        OliviaDbException lastRefusal = null;
        for (int sent = 0; ; sent++) {
            try {
                if (!alone) {
                    return link.txn(body);
                }
                String path = first.json.get("path").asText();
                if (first.kind == Op.Kind.DELETE) {
                    return link.write("DELETE", path, null, key);
                }
                return link.write("POST", path, body, key);
            } catch (OliviaDbException.OutcomeUnknownException e) {
                unknown = e;
                lastRefusal = null;
            } catch (OliviaDbException e) {
                if (key != null
                        && !applications
                        && unknown == null
                        && e.status() == 422
                        // 0.7.1 names it by {@code reason}; 0.7.0 only in the detail.
                        && ("idempotency-not-kept".equals(e.reason().orElse(null))
                                || String.valueOf(e.detail()).startsWith("idempotency_key:"))) {
                    // The profile keeps no result for a key: nothing was done; send it without one.
                    keyed = false;
                    return submit(ops, null, false);
                }
                if (unknown == null) {
                    throw e;
                }
                lastRefusal = e;
                // Once the outcome is unknown, only an answer that says nothing about it is waited out.
                if (!(e.retryable()
                        || e instanceof OliviaDbException.UnavailableException
                        || e instanceof OliviaDbException.RateLimitedException)) {
                    throw unknown(unknown, lastRefusal, key);
                }
            }
            if (key == null || sent == RESENDS || !pause(100L << sent)) {
                throw unknown(unknown, lastRefusal, key);
            }
        }
    }

    private static OutcomeUnknownException unknown(
            OliviaDbException.OutcomeUnknownException first, OliviaDbException then, String key) {
        if (then == null || then == first) {
            return new OutcomeUnknownException(first.status(), first.problem(), first, key);
        }
        String head = first.detail() == null || first.detail().isEmpty() ? first.getMessage() : first.detail();
        String tail = then.detail() == null || then.detail().isEmpty() ? then.getMessage() : then.detail();
        if (tail.equals(head)) {
            return new OutcomeUnknownException(first.status(), first.problem(), first, key);
        }
        var p = first.problem().isObject()
                ? ((ObjectNode) first.problem()).deepCopy()
                : com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
        p.put("type", "outcome-unknown").put("detail", head + "; then " + tail).put("retryable", false);
        return new OutcomeUnknownException(504, p, first, key);
    }

    private static boolean pause(long ms) {
        try {
            Thread.sleep(ms);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Sends and applies: {@code checks} are the dependencies, sent first. */
    void commit(List<Op> checks, List<Op> writes, String applicationKey) {
        List<Op> ops = new ArrayList<>(checks);
        // A condition on the result is judged on what all the writes leave, wherever it was called.
        writes.stream().filter(o -> !o.afterWrites).forEach(ops::add);
        writes.stream().filter(o -> o.afterWrites).forEach(ops::add);
        String key = applicationKey != null ? applicationKey : keyed ? newKey() : null;
        JsonNode answer;
        try {
            answer = submit(ops, key, applicationKey != null);
        } catch (OutcomeUnknownException e) {
            // No object written is known to hold the server's values.
            for (Op o : writes) {
                spoil(o.old);
                if (o.kind != Op.Kind.INSERT) {
                    spoil(o.entity);
                }
            }
            throw e;
        } catch (OliviaDbException e) {
            throw refused(e, ops, checks.size());
        }
        apply(answer, ops, checks.size());
    }

    private void spoil(Object entity) {
        State s = entity == null ? null : state(entity);
        if (s != null) {
            s.stale = true;
        }
    }

    /** The exception a refusal becomes. */
    private RuntimeException refused(OliviaDbException e, List<Op> ops, int checks) {
        Integer index = e.opIndex().isPresent()
                ? Integer.valueOf(e.opIndex().getAsInt())
                : (ops.size() == 1 ? Integer.valueOf(0) : null);
        if (index == null || index < 0 || index >= ops.size()) {
            return e;
        }
        Op op = ops.get(index);
        boolean changed =
                e instanceof OliviaDbException.StaleRecordException || e instanceof OliviaDbException.GoneException;
        if (index < checks) {
            if (changed && "unchanged".equals(op.json.path("op").asText())) {
                return new ConcurrentUpdateException(e.status(), e.problem(), !op.given);
            }
            if (!op.byField) {
                return e;
            }
        }
        if (op.byField && e.status() == 412) {
            return new ConcurrentUpdateException(e.status(), e.problem(), false);
        }
        Address<?> a = op.address;
        if (e instanceof OliviaDbException.NotFoundException) {
            return a == null ? e : missing(a, e);
        }
        if (e instanceof OliviaDbException.DuplicateKeyException && op.info.alreadyExists != null) {
            return declared(op.info.alreadyExists, new Refusal(Refusal.Kind.ALREADY_EXISTS, a, null, null, e));
        }
        if (e instanceof OliviaDbException.UniqueViolationException) {
            for (var i : op.info.indexes) {
                String index0 = e.index().orElse("");
                if (i.name().equals(index0) && i.raises() != RuntimeException.class) {
                    return declared(i.raises(), new Refusal(Refusal.Kind.UNIQUE_INDEX, a, index0, null, e));
                }
            }
        }
        if (e instanceof OliviaDbException.ConditionFailedException) {
            String name = e.conditionName().orElse("");
            var type = op.info.conditions.get(name);
            if (type != null) {
                return declared(type, new Refusal(Refusal.Kind.CONDITION, a, null, name, e));
            }
        }
        if (e.status() == 412 && op.kind == Op.Kind.CHECK && op.raises != null) {
            return declared(op.raises, new Refusal(Refusal.Kind.CHECK, a, null, null, e));
        }
        return e;
    }

    private void apply(JsonNode answer, List<Op> ops, int checks) {
        boolean alone = ops.size() == 1 && ops.get(0).direct;
        String version = answer.path("version").asText("");
        Version at = version.isEmpty() ? null : Version.parse(version);
        boolean replayed = answer.path("replayed").asBoolean(false);
        JsonNode results = answer.path("results");
        for (int i = checks; i < ops.size(); i++) {
            Op o = ops.get(i);
            JsonNode result = alone ? answer : results.path(i);
            Outcome outcome = alone
                    ? (o.kind == Op.Kind.INSERT ? Outcome.INSERTED : Outcome.DELETED)
                    : Outcome.of(result.path("op").asText(o.json.path("op").asText()));
            spoil(o.old);
            Object value = null;
            Throwable unreadable = null;
            // The change is committed: what cannot be read is said by the receipt, nothing is thrown from here.
            try {
                // An inserted node's path says which of the nodes with its key it is.
                String path = result.path("path").asText("");
                if (o.address == null
                        || (o.kind == Op.Kind.INSERT
                                && o.address.twin == null
                                && path.lastIndexOf('~') > path.lastIndexOf('/'))) {
                    o.address = addressOf(path);
                    o.receipt.at(o.address);
                }
                if (o.kind == Op.Kind.DELETE || o.kind == Op.Kind.REQUIRE) {
                    spoil(o.entity);
                } else if (o.kind != Op.Kind.CHECK) {
                    value = refresh(o, result.get("values"), at);
                }
            } catch (VirtualMachineError e) {
                throw e;
            } catch (Throwable e) {
                unreadable = e;
                unread(o, at);
            }
            o.receipt.fill(at, outcome, replayed, value);
            o.receipt.unreadable(unreadable);
        }
    }

    /** The written object could not be given the node's new state: it is stale. */
    private void unread(Op o, Version at) {
        Object entity = o.entity;
        if (entity == null) {
            return;
        }
        State s = state(entity);
        if (s == null) {
            if (o.address == null) {
                return;
            }
            s = new State(this, o.address, at, null);
            Tracking.put(entity, s);
        }
        s.txn = null;
        s.stale = true;
    }

    /** The written object with every field as the node now is, or stale. */
    private Object refresh(Op o, JsonNode fields, Version version) {
        Object entity = o.entity;
        State s = entity == null ? null : state(entity);
        Info info = o.info;
        if (info.node().disc != null) {
            if (entity != null) {
                info = info(entity.getClass());
            } else if (fields != null && fields.has(info.node().disc)) {
                info = concrete(info, fields, o.address);
            }
        }
        boolean whole = fields != null && whole(info, fields);
        if (entity == null) {
            return whole ? build(info, o.address, fields(fields), text(version), null) : null;
        }
        if (s == null) {
            s = new State(this, o.address, version, null);
        }
        s.txn = null;
        if (info.cls.isRecord()) {
            // The application's record stays as it was made; the receipt has the node as it is.
            if (o.kind != Op.Kind.INSERT) {
                s.stale = true;
                Tracking.put(entity, s);
            }
            return whole ? build(info, o.address, fields(fields), text(version), null) : null;
        }
        s.address = o.address;
        if (info.disc != null) {
            s.member = fields != null && fields.has(info.disc)
                    ? fields.get(info.disc).asText()
                    : s.member;
        }
        if (!whole) {
            s.stale = true;
            Tracking.put(entity, s);
            return null;
        }
        Map<String, Object> values = values(info, o.address, fields);
        for (Info.Prop p : info.props.values()) {
            Reflect.set(p.field(), entity, p.held(values.get(p.name())));
        }
        if (info.version != null) {
            Reflect.set(info.version, entity, version);
        }
        s.version = version;
        s.stale = false;
        s.loaded = snapshot(info, entity);
        Tracking.put(entity, s);
        return entity;
    }

    /** Every field of the class is in the answer; one that is left out is one the profile does not show. */
    private static boolean whole(Info info, JsonNode fields) {
        return info.props.values().stream()
                .allMatch(p -> p.key() || (p.optional() ? fields.has(p.name()) : fields.hasNonNull(p.name())));
    }

    private static String text(Version v) {
        return v == null ? "" : v.toString();
    }

    private static ObjectNode fields(JsonNode values) {
        ObjectNode node = JSON.objectNode();
        node.set("fields", values);
        return node;
    }

    // ---- writes outside a transaction ----

    @SuppressWarnings("unchecked")
    private <T> Receipt<T> send(Op o) {
        commit(List.of(), List.of(o), null);
        return (Receipt<T>) o.receipt;
    }

    private void outside(Object entity) {
        State s = entity == null ? null : state(entity);
        if (s != null && s.txn != null) {
            throw new StaleEntityException(s.address + ": this object is a transaction's: write it through tx");
        }
    }

    /** Inserts root {@code entity} in a single-operation transaction (or joins an active transaction). */
    public <T> Receipt<T> insert(T entity) {
        Tx tx = current().orElse(null);
        if (tx != null) {
            return tx.insert(entity);
        }
        return send(insert(null, entity));
    }

    /** Inserts child {@code entity} under {@code parent} in a single-operation transaction (or joins an active transaction). */
    public <T> Receipt<T> insertUnder(Object parent, T entity) {
        Tx tx = current().orElse(null);
        if (tx != null) {
            return tx.insertUnder(parent, entity);
        }
        return send(insert(target(parent), entity));
    }

    /** The guard of an {@code ifVersion}: the node has not been written since the version. */
    Op since(Address<?> a, Version version) {
        ObjectNode json = op("unchanged", a.path).put("since", version.toString());
        Op o = new Op(Op.Kind.CHECK, json, a.info, a);
        o.given = true;
        return o;
    }

    private <T> Receipt<T> changed(Change c, boolean byField, Version ifVersion) {
        outside(c.before());
        List<Op> checks = new ArrayList<>();
        if (ifVersion != null) {
            checks.add(since(c.state().address, ifVersion));
        }
        if (c.fields().isEmpty()) {
            if (!checks.isEmpty()) {
                commit(checks, List.of(), null);
            }
            Receipt<T> r = new Receipt<>(c.state().address);
            unchanged(r, c.state());
            return r;
        }
        Op write = c.write();
        checks.add(0, byField ? c.check() : c.guard());
        commit(checks, List.of(write), null);
        @SuppressWarnings("unchecked")
        Receipt<T> r = (Receipt<T>) write.receipt;
        return r;
    }

    /** Persists mutated fields of loaded {@code entity} guarded by its loaded version. */
    public <T> Receipt<T> save(T entity) {
        Tx tx = current().orElse(null);
        if (tx != null) {
            return tx.save(entity);
        }
        return changed(change(entity, entity, false), false, null);
    }

    /**
     * As {@link #save(Object)}, and only if the node was not written since {@code ifVersion}, a version the caller read
     * earlier such as the {@code ETag} of a former request ({@link Version#parse}); {@code null} adds nothing.
     *
     * @throws ConcurrentUpdateException when the node was written since either version
     */
    public <T> Receipt<T> save(T entity, Version ifVersion) {
        Tx tx = current().orElse(null);
        if (tx != null) {
            return tx.save(entity, ifVersion);
        }
        return changed(change(entity, entity, false), false, ifVersion);
    }

    /** As {@link #update(Object, Object)}, with the {@code ifVersion} of {@link #save(Object, Version)}. */
    public <T> Receipt<T> update(T before, T after, Version ifVersion) {
        Tx tx = current().orElse(null);
        if (tx != null) {
            return tx.update(before, after, ifVersion);
        }
        return changed(change(before, after, true), false, ifVersion);
    }

    /** Persists differences between loaded {@code before} and {@code after} guarded by {@code before}'s loaded version. */
    public <T> Receipt<T> update(T before, T after) {
        Tx tx = current().orElse(null);
        if (tx != null) {
            return tx.update(before, after);
        }
        return changed(change(before, after, true), false, null);
    }

    /**
     * Makes the node of {@code loaded} the case of {@code next} in one request, guarded by what {@code loaded} was read
     * at; {@code loaded} is stale afterwards and {@code next} is the node (spec sdk-model.md 1.5).
     */
    public <T> Receipt<T> changeCase(Object loaded, T next) {
        Tx tx = current().orElse(null);
        if (tx != null) {
            return tx.changeCase(loaded, next);
        }
        outside(loaded);
        Op write = caseChange(loaded, next);
        commit(List.of(guardOf(loaded(loaded))), List.of(write), null);
        @SuppressWarnings("unchecked")
        Receipt<T> r = (Receipt<T>) write.receipt;
        return r;
    }

    /** Persists mutated fields of loaded {@code entity} guarded per changed field rather than whole-node version. */
    public <T> Receipt<T> saveByField(T entity) {
        Tx tx = current().orElse(null);
        if (tx != null) {
            return tx.saveByField(entity);
        }
        return changed(change(entity, entity, false), true, null);
    }

    /** Persists differences between loaded {@code before} and {@code after} guarded per changed field. */
    public <T> Receipt<T> updateByField(T before, T after) {
        Tx tx = current().orElse(null);
        if (tx != null) {
            return tx.updateByField(before, after);
        }
        return changed(change(before, after, true), true, null);
    }

    /** Deletes the node whatever its version. */
    public <T> Receipt<T> delete(Address<T> address) {
        Tx tx = current().orElse(null);
        if (tx != null) {
            return tx.delete(address);
        }
        return send(deletion(resolve(address), null));
    }

    /** Deletes the node if nobody changed it since this object was loaded. */
    public <T> Receipt<T> delete(T entity) {
        Tx tx = current().orElse(null);
        if (tx != null) {
            return tx.delete(entity);
        }
        return deleteLoaded(entity, null);
    }

    /** As {@link #delete(Address)}, only if the node was not written since {@code ifVersion}. */
    public <T> Receipt<T> delete(Address<T> address, Version ifVersion) {
        Tx tx = current().orElse(null);
        if (tx != null) {
            return tx.delete(address, ifVersion);
        }
        if (ifVersion == null) {
            return delete(address);
        }
        Op o = deletion(resolve(address), null);
        commit(List.of(since(o.address, ifVersion)), List.of(o), null);
        @SuppressWarnings("unchecked")
        Receipt<T> r = (Receipt<T>) o.receipt;
        return r;
    }

    /** As {@link #delete(Object)}, and only if the node was not written since {@code ifVersion} either. */
    public <T> Receipt<T> delete(T entity, Version ifVersion) {
        Tx tx = current().orElse(null);
        if (tx != null) {
            return tx.delete(entity, ifVersion);
        }
        return deleteLoaded(entity, ifVersion);
    }

    private <T> Receipt<T> deleteLoaded(T entity, Version ifVersion) {
        outside(entity);
        State s = loaded(entity);
        Op o = deletion(s.address, entity);
        List<Op> checks = new ArrayList<>(List.of(guardOf(s)));
        if (ifVersion != null) {
            checks.add(since(s.address, ifVersion));
        }
        commit(checks, List.of(o), null);
        @SuppressWarnings("unchecked")
        Receipt<T> r = (Receipt<T>) o.receipt;
        return r;
    }

    // ---- transactions ----

    /** The stored result of the transaction committed under this key, or empty. */
    public Optional<TxnResult> txnResult(String key) {
        ObjectNode body = JSON.objectNode().put("lookup", true).put("idempotency_key", key);
        JsonNode answer;
        try {
            answer = link.txn(body);
        } catch (OliviaDbException.NotFoundException e) {
            return Optional.empty();
        }
        Version at = Version.parse(answer.path("version").asText());
        List<Receipt<?>> receipts = new ArrayList<>();
        for (JsonNode r : answer.path("results")) {
            String op = r.path("op").asText();
            JsonNode fields = r.get("values");
            // These wrote nothing and have no receipt (sdk-model.md 5.5); a stored require is an update.
            if ("unchanged".equals(op) || "check".equals(op) || "read".equals(op)) {
                continue;
            }
            Address<?> a = null;
            Object value = null;
            Throwable unreadable = null;
            try {
                a = r.has("path") ? addressOf(r.get("path").asText()) : null;
                if (a != null && fields != null && whole(a.info, fields)) {
                    value = build(a.info, a, fields(fields), at.toString(), null);
                }
            } catch (VirtualMachineError e) {
                throw e;
            } catch (Throwable e) {
                unreadable = e;
            }
            Receipt<?> receipt = new Receipt<>(a);
            receipt.fill(at, Outcome.of(op), true, value);
            receipt.unreadable(unreadable);
            receipts.add(receipt);
        }
        return Optional.of(new TxnResult(at, List.copyOf(receipts)));
    }

    /**
     * Runs {@code work} and commits it, again when a node it read changed: one run and at most three more. {@code work}
     * may run more than once: mail, payments and logs that must happen once go after the commit.
     */
    public <R> R runTxn(Function<Tx, R> work) {
        return run(work, null, 4);
    }

    /** Runs {@code work} and commits it, retrying up to three times on read-dependency conflicts (412). */
    public void runTxn(Consumer<Tx> work) {
        run(taking(work), null, 4);
    }

    /**
     * As {@link #runTxn(Function)} with options. With the application's key, a transaction already committed under it is
     * not run again: {@link AlreadyCommittedException}, the success path after a restart, carries its result.
     */
    public <R> R runTxn(TxnOptions options, Function<Tx, R> work) {
        return run(work, options.key, options.attempts);
    }

    /** Runs {@code work} with explicit {@code options} (such as an idempotency key and retry attempt limit). */
    public void runTxn(TxnOptions options, Consumer<Tx> work) {
        run(taking(work), options.key, options.attempts);
    }

    /** Runs {@code work} once and commits it. */
    public <R> R transaction(Function<Tx, R> work) {
        return run(work, null, 1);
    }

    /** Runs {@code work} once without automatic conflict retry and commits it. */
    public void transaction(Consumer<Tx> work) {
        run(taking(work), null, 1);
    }

    private static Function<Tx, Void> taking(Consumer<Tx> work) {
        return tx -> {
            work.accept(tx);
            return null;
        };
    }

    private <R> R run(Function<Tx, R> work, String key, int attempts) {
        if (key != null) {
            Optional<TxnResult> done = txnResult(key);
            if (done.isPresent()) {
                throw new AlreadyCommittedException(done.get());
            }
        }
        for (int attempt = 1; ; attempt++) {
            Tx tx = new Tx(this, false);
            boolean committed = false;
            try {
                R result = work.apply(tx);
                tx.commit(key);
                committed = true;
                return result;
            } catch (ConcurrentUpdateException e) {
                if (!e.rerun || attempt >= attempts) {
                    throw e;
                }
            } finally {
                tx.end(committed);
            }
            // 1 to min(20 * 2^(k-1), 200) ms, so that writers of one record do not push each other out.
            if (!pause(ThreadLocalRandom.current().nextLong(1, Math.min(10L << Math.min(attempt, 5), 200) + 1))) {
                throw new IllegalStateException("interrupted between two runs of a transaction");
            }
        }
    }
}
