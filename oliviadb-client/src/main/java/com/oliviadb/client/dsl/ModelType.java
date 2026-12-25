// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * A node type as generated code describes it: what the runtime decodes a node into its model by,
 * and writes patches and new nodes by. Generated code makes one with {@link #of}, naming each
 * field once with a typed {@link FieldType}; the runtime derives the rest (the field numbers of
 * {@link #numbered}, the types as text, the write table), so a change to what the runtime keeps
 * does not change generated code.
 *
 * @param <M> the model
 */
public final class ModelType<M> {
    private final String tpath;
    private final String layout;
    private final List<Numbered> numbered;
    private final Map<String, F> key;
    private final boolean twin;
    private final Map<String, F> fields;
    private final Map<String, Child> children;
    private final Map<String, F> decl;
    private final List<String> writable;
    /** The properties the update grant lets change; {@code null}: code generated before 0.6 does not say. */
    private final List<String> granted;
    /** The last key part is {@code auto per_parent}: a new node does not give it, the insert goes to {@code .../+}. */
    private final boolean autoKey;

    private final Function<Row, M> make;

    private ModelType(
            String tpath,
            String layout,
            List<Numbered> numbered,
            Map<String, F> key,
            boolean twin,
            Map<String, F> fields,
            Map<String, Child> children,
            Map<String, F> decl,
            List<String> writable,
            List<String> granted,
            boolean autoKey,
            Function<Row, M> make) {
        this.autoKey = autoKey;
        this.tpath = tpath;
        this.layout = layout;
        this.numbered = numbered;
        this.key = key;
        this.twin = twin;
        this.fields = fields;
        this.children = children;
        this.decl = decl;
        this.writable = writable;
        this.granted = granted;
        this.make = make;
    }

    /** The type path ({@code Customer/Account}). */
    public String tpath() {
        return tpath;
    }

    /** The layout id ({@code sha256:...}) in the schema the code was generated from. */
    public String layout() {
        return layout;
    }

    /**
     * The model's fields by number, with their types as text: how a node written with another
     * layout of the type is read ({@link #adapt}).
     */
    public List<Numbered> numbered() {
        return numbered;
    }

    /** The key parts. */
    public Map<String, F> key() {
        return key;
    }

    /**
     * Whether the last key part is {@code auto per_parent} (spec/schema.md 4.11): the server assigns
     * it, so a new node does not carry it and an insert goes to {@code .../+}.
     */
    public boolean autoKey() {
        return autoKey;
    }

    /** Whether nodes are twins (an ordinal in their paths). */
    public boolean twin() {
        return twin;
    }

    /** The fields a read shows (masked ones as strings). */
    public Map<String, F> fields() {
        return fields;
    }

    /** The child listings a tree read fills. */
    public Map<String, Child> children() {
        return children;
    }

    /** Every field of the type as declared: what patches and new nodes are written with. */
    public Map<String, F> decl() {
        return decl;
    }

    /** The model's components a write may send back (not masked). */
    public List<String> writable() {
        return writable;
    }

    /** The model from the values by the language's names. */
    public Function<Row, M> make() {
        return make;
    }

    /**
     * A child listing.
     *
     * @param type the child type's name
     * @param model its table
     */
    public record Child(String type, Supplier<ModelType<?>> model) {}

    /**
     * A field by number: its name and its type as type descriptors write it ({@code string(80)},
     * {@code decimal(18,2)}, the canonical JSON of an enum or a reference).
     *
     * @param number the field's number
     * @param name its name
     * @param type its type
     */
    public record Numbered(int number, String name, String type) {}

    /**
     * The value a field has in a version written before the field existed ({@code spec/schema.md}
     * 4.5), by its type as descriptors write it, in the network API's JSON form: an empty string,
     * zero, false, the first member of an enum, 1970-01-01 for a date and 1970-01-01T00:00:00Z for
     * a timestamp, bytes of zeros, an empty reference.
     */
    public static JsonNode defaultOf(String ty) {
        JsonNodeFactory j = JsonNodeFactory.instance;
        if (ty.startsWith("string(") || "text".equals(ty)) {
            return j.textNode("");
        }
        if (ty.startsWith("bytes(") && ty.endsWith(")")) {
            return j.textNode("00"
                    .repeat(Integer.parseInt(ty.substring(6, ty.length() - 1).trim())));
        }
        if (ty.startsWith("decimal(") && ty.endsWith(")")) {
            String[] p = ty.substring(8, ty.length() - 1).split(",");
            int scale = p.length > 1 ? Integer.parseInt(p[1].trim()) : 0;
            return j.textNode(scale == 0 ? "0" : "0." + "0".repeat(scale));
        }
        if (ty.startsWith("int") || ty.startsWith("uint")) {
            return j.numberNode(0);
        }
        switch (ty) {
            case "date":
                return j.textNode("1970-01-01");
            case "timestamp":
                return j.textNode("1970-01-01T00:00:00.000000Z");
            case "bool":
                return j.booleanNode(false);
            case "float64":
                return j.numberNode(0.0);
            default:
                JsonNode v = json(ty);
                if (v != null && v.path("enum").isArray() && v.path("enum").size() > 0) {
                    return v.path("enum").get(0).path("name");
                }
                return j.textNode("");
        }
    }

    /**
     * The number of the interface generated code and this runtime share. Generated code calls
     * {@link #requireRuntime} when its classes load; a code generated for another interface (a
     * release that changed what generated code calls) fails there with a message naming both
     * releases, not later with a {@code NoSuchMethodError} or a wrong decode.
     */
    public static final int RUNTIME_ABI = 2;

    /**
     * Checks that code generated by {@code oliviadb codegen --lang java} of release {@code generator}
     * for runtime interface {@code abi} matches this runtime.
     *
     * @return {@code abi}, so that generated code holds it in a constant
     * @throws IllegalStateException when the interfaces differ
     */
    public static int requireRuntime(String generator, int abi) {
        if (abi != RUNTIME_ABI) {
            String v = ModelType.class.getPackage().getImplementationVersion();
            throw new IllegalStateException("code generated by oliviadb " + generator + " needs runtime interface "
                    + abi + ", but oliviadb-client " + (v == null ? "(unknown version)" : v) + " has interface "
                    + RUNTIME_ABI + ": generate the code with the oliviadb of the release of the client, or use the"
                    + " client of the release that generated it");
        }
        return abi;
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper MAPPER =
            new com.fasterxml.jackson.databind.ObjectMapper();

    private static JsonNode json(String text) {
        try {
            return MAPPER.readTree(text);
        } catch (java.io.IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Whether a value written as type {@code written} reads as type {@code model} under the same
     * field number: the same type, an enum one of the two widens (every member of the narrower,
     * name and stored value, is in the wider: the model's widens the written one when new code
     * reads an older node, the written one widens the model's when code a version behind reads a
     * newer node), or a reference (its value is the target's path either way). A node of the
     * second kind is read only if it holds none of the members the model lacks, see {@link
     * #adapt}.
     */
    public static boolean compatible(String written, String model) {
        if (written.equals(model) || widensToChars(written, model) || widensToChars(model, written)) {
            return true;
        }
        JsonNode w = json(written);
        JsonNode m = json(model);
        if (w == null || m == null || !w.isObject() || !m.isObject()) {
            return false;
        }
        if (w.path("enum").isArray() && m.path("enum").isArray()) {
            return members(w.path("enum"), m.path("enum")) || members(m.path("enum"), w.path("enum"));
        }
        return w.has("ref") && m.has("ref");
    }

    private static final java.util.regex.Pattern STRING =
            java.util.regex.Pattern.compile("string\\((\\d+)( chars)?(,.*)?\\)");

    /**
     * {@code string(n)} or {@code string(n chars)} to {@code string(m chars)} of the same collation, m at least n: the
     * widening of spec schema.md 4.17, which reads either way (sdk-dsl.md 1).
     */
    private static boolean widensToChars(String from, String to) {
        var a = STRING.matcher(from);
        var b = STRING.matcher(to);
        return a.matches()
                && b.matches()
                && b.group(2) != null
                && java.util.Objects.equals(a.group(3), b.group(3))
                && Integer.parseInt(b.group(1)) >= Integer.parseInt(a.group(1));
    }

    /** Whether every member (name and stored value) of {@code a} is in {@code b}. */
    private static boolean members(JsonNode a, JsonNode b) {
        for (JsonNode x : a) {
            boolean found = false;
            for (JsonNode y : b) {
                found |=
                        x.path("name").equals(y.path("name")) && x.path("value").equals(y.path("value"));
            }
            if (!found) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasMember(JsonNode enumType, JsonNode name) {
        for (JsonNode y : enumType.path("enum")) {
            if (y.path("name").equals(name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The node as this model's layout shows it ({@code spec/sdk-dsl.md} 1): as it is when written
     * with that layout; else its fields read by field number from the writer layout's fields
     * ({@code layouts}, null: none known): a field the writer's layout lacks gets the value the
     * server showed for it, null for an optional field it did not show or else its type's default, a field the model lacks is left out, a field
     * under another name is renamed. A field whose written type conflicts with the model's is a
     * {@link SchemaMismatchException} naming it and both types.
     */
    public JsonNode adapt(JsonNode v, Function<String, List<Numbered>> layouts) {
        try {
            return adaptNode(v, layouts);
        } catch (SchemaMismatchException e) {
            // Name the node, not only the type: a listing fails as a whole, and the caller must be able to find
            // the node that holds the unknown member (OliviaDB/oliviadb#85).
            String at = v.path("path").asText("");
            throw at.isEmpty() ? e : e.at(at);
        }
    }

    private JsonNode adaptNode(JsonNode v, Function<String, List<Numbered>> layouts) {
        String got = v.path("layout").asText("");
        if (got.equals(layout)) {
            return v;
        }
        List<Numbered> written = layouts == null ? null : layouts.apply(got);
        if (written == null) {
            throw new SchemaMismatchException(tpath + ": the node was written with layout " + got
                    + ", whose fields the connection does not know (the generated code has " + layout + ")");
        }
        // A schema may be numbered in two places (spec/sdk-dsl.md 1): a name of the model under another
        // number is read by number only when the server has had the model's layout.
        for (Numbered n : numbered) {
            Numbered there = written.stream()
                    .filter(x -> x.name().equals(n.name()) && x.number() != n.number())
                    .findFirst()
                    .orElse(null);
            if (there != null) {
                if (layouts.apply(layout) == null) {
                    throw new SchemaMismatchException(tpath + "." + n.name() + ": field " + n.number()
                            + " in the generated code and field " + there.number() + " in layout " + got
                            + " of the server, which does not have the generated code's layout " + layout
                            + ": the numbers were given in two places; generate the code from the schema and its"
                            + " lock file");
                }
                break;
            }
        }
        JsonNode had = v.path("fields");
        ObjectNode out = JsonNodeFactory.instance.objectNode();
        for (Numbered n : numbered) {
            Numbered w = written.stream()
                    .filter(x -> x.number() == n.number())
                    .findFirst()
                    .orElse(null);
            if (w != null) {
                if (!compatible(w.type(), n.type())) {
                    throw new SchemaMismatchException(tpath + "." + n.name() + " (field " + n.number()
                            + "): the node was written with layout " + got + ", where the field is " + w.type()
                            + "; the generated code has " + n.type());
                }
                if (had.has(w.name())) {
                    JsonNode value = had.get(w.name());
                    JsonNode me = json(n.type());
                    if (me != null && me.path("enum").isArray() && value.isTextual() && !hasMember(me, value)) {
                        // The written enum widens the model's (the code is a version behind): a
                        // member the code lacks is refused, not guessed (spec/sdk-dsl.md 1).
                        throw new SchemaMismatchException(tpath + "." + n.name() + " (field " + n.number()
                                + "): the node, written with layout " + got + ", holds the enum member "
                                + value.asText() + ", which the generated code (layout " + layout
                                + ") does not have; regenerate it");
                    }
                    out.set(n.name(), value);
                }
            } else {
                // A field the writer's layout lacks: what the server showed (null for an optional
                // field it has no value for); an optional field it did not show has no value yet
                // (null, not the type's default: OliviaDB/oliviadb#316); else its type's default.
                F d = decl.get(n.name());
                boolean optional = d != null && !d.required();
                out.set(
                        n.name(),
                        had.has(n.name())
                                ? had.get(n.name())
                                : optional ? JsonNodeFactory.instance.nullNode() : defaultOf(n.type()));
            }
        }
        ObjectNode copy = ((ObjectNode) v).deepCopy();
        copy.set("fields", out);
        copy.put("layout", layout);
        return copy;
    }

    private static String nodeName(JsonNode v) {
        return v.path("type").asText("?");
    }

    /** The node's path for a message ({@code Account/A-1}), else its type. */
    private static String where(JsonNode v) {
        return v.path("path").asText(nodeName(v));
    }

    private static Object read(JsonNode v, JsonNode where, F f, boolean required) {
        JsonNode x = where.get(f.name());
        if (x == null || x.isNull()) {
            if (required) {
                throw new DecodeException(where(v) + "." + f.name() + ": the answer has no field " + f.name()
                        + " (a profile that does not show it: generate the code with that profile)");
            }
            return null;
        }
        Object out = f.conv().apply(x);
        if (out == null) {
            if (x.isTextual() && f.conv() instanceof FieldType.EnumDecoder) {
                throw unknownMember(v, f, x);
            }
            throw new DecodeException(where(v) + "." + f.name() + ": " + x
                    + " is not of the field's type (a masked value: generate the code with the caller's profile)");
        }
        return out;
    }

    private static DecodeException unknownMember(JsonNode v, F f, Object value) {
        return new DecodeException(where(v) + "." + f.name() + ": enum member " + value
                + " is unknown to the generated code; regenerate from the server schema and profile");
    }

    private static void readFields(JsonNode v, Map<String, F> defs, Map<String, Object> out) {
        JsonNode fields = v.path("fields");
        for (Map.Entry<String, F> e : defs.entrySet()) {
            F f = e.getValue();
            Object x = read(v, fields, f, f.required());
            if (x == null) {
                continue;
            }
            if (f.cases() != null) {
                F.CaseType c = f.cases().get((String) x);
                if (c == null) {
                    throw unknownMember(v, f, JsonNodeFactory.instance.textNode((String) x));
                }
                Map<String, Object> kw = new HashMap<>();
                readFields(v, c.fields(), kw);
                Map<String, String> names = new HashMap<>();
                c.fields().forEach((k, cf) -> names.put(k, cf.name()));
                x = c.make().apply(new Row(kw, v.path("path").asText(nodeName(v)), names));
            }
            out.put(e.getKey(), x);
        }
    }

    /**
     * The model of a node in the network API's node form, without writer layouts: a node of
     * another layout is a {@link SchemaMismatchException}.
     */
    public M decode(JsonNode v) {
        return decode(v, null);
    }

    /**
     * The model of a node in the network API's node form: checked to be of this type, and read by
     * the layout the generated code knows (a node of another layout through {@link #adapt}).
     */
    public M decode(JsonNode node, Function<String, List<Numbered>> layouts) {
        return decode(node, layouts, null);
    }

    /**
     * As above; {@code cuts} is the {@code next} member of the tree's root: the server names there every
     * listing of the tree that it cut (the nodes below the root carry none), so the lists of a cut
     * tree are {@link Children#isCut}.
     */
    private M decode(JsonNode node, Function<String, List<Numbered>> layouts, JsonNode cuts) {
        String got = nodeName(node);
        if (!got.equals(tpath.substring(tpath.lastIndexOf('/') + 1))) {
            throw new DecodeException("a " + got + " node where the generated code reads " + tpath);
        }
        JsonNode v = adapt(node, layouts);
        Map<String, Object> out = new HashMap<>();
        JsonNode key = v.path("key");
        for (Map.Entry<String, F> e : this.key.entrySet()) {
            if (!key.has(e.getValue().name())) {
                throw new DecodeException(where(v) + "." + e.getValue().name() + ": the answer has no key part "
                        + e.getValue().name());
            }
            out.put(e.getKey(), read(v, key, e.getValue(), true));
        }
        if (twin && key.path("~").isTextual()) {
            out.put("ordinal", key.path("~").textValue());
        }
        readFields(v, fields, out);
        if (!children.isEmpty()) {
            JsonNode kids = v.get("children");
            JsonNode cutAt = cuts != null ? cuts : v.path("next");
            boolean cutTree = cutAt.size() > 0;
            String at = v.path("path").asText("");
            for (Map.Entry<String, Child> e : children.entrySet()) {
                if (kids == null) {
                    out.put(e.getKey(), Children.notRead());
                    continue;
                }
                List<Object> list = new ArrayList<>();
                ModelType<?> m = e.getValue().model().get();
                for (JsonNode c : kids.path(e.getValue().type())) {
                    list.add(m.decode(c, layouts, cutAt));
                }
                // A listing each(n) cut says where to go on: "next": {"<listing path>": "<next>"}.
                JsonNode cut = cutAt.path(at + "/" + e.getValue().type());
                out.put(
                        e.getKey(),
                        Children.read(
                                list,
                                cut.isTextual() ? cut.textValue() : null,
                                v.path("version").asLong(0),
                                cutTree));
            }
        }
        JsonNode at = v.path("path");
        Row r = row(out, at.asText(tpath));
        if (!at.isTextual()) {
            return make.apply(r);
        }
        Path path = Path.of(at.textValue());
        M model = make.apply(r.located(path));
        path.readAs(model);
        return model;
    }

    /** The decoded values as the decoder reads them: errors name the node and the field. */
    Row row(Map<String, Object> values, String where) {
        Map<String, String> names = new HashMap<>();
        for (Map<String, F> t : List.of(key, fields, decl)) {
            t.forEach((k, f) -> names.put(k, f.name()));
        }
        return new Row(values, where, names);
    }

    /** A record's component by name. */
    static Object component(Object rec, String name) {
        for (RecordComponent c : rec.getClass().getRecordComponents()) {
            if (c.getName().equals(name)) {
                try {
                    return c.getAccessor().invoke(rec);
                } catch (IllegalAccessException | InvocationTargetException e) {
                    throw new IllegalStateException(e);
                }
            }
        }
        throw new IllegalArgumentException(rec.getClass().getName() + " has no component " + name);
    }

    /** Values by the language's names as the network API's {@code fields} (a case with its discriminator). */
    static ObjectNode encode(Map<String, F> defs, Map<String, ?> values, ObjectNode out) {
        return encode(defs, values, out, true);
    }

    /** As {@link #encode(Map, Map, ObjectNode)}; {@code check} false skips the types' constraints (a delta to add). */
    static ObjectNode encode(Map<String, F> defs, Map<String, ?> values, ObjectNode out, boolean check) {
        return encode(defs, values, out, check, false);
    }

    /**
     * As above; {@code clearNulls} sends {@code null} for an optional field whose value is null (a
     * {@code put} writes the whole node: an optional field left out would keep its old value on a
     * node that exists), where otherwise a null is left out of the body.
     */
    static ObjectNode encode(
            Map<String, F> defs, Map<String, ?> values, ObjectNode out, boolean check, boolean clearNulls) {
        for (Map.Entry<String, ?> e : values.entrySet()) {
            F f = defs.get(e.getKey());
            Object x = e.getValue();
            if (f != null && x == null && clearNulls && !f.required() && f.cases() == null) {
                out.putNull(f.name());
                continue;
            }
            if (f != null && x == null && f.required() && f.cases() == null) {
                // A required field left out of the body would be a server error or, worse, a
                // default: say which one (OliviaDB/oliviadb#350).
                throw new IllegalArgumentException(e.getKey() + ": the field is required; null is not a value of it");
            }
            if (f == null || x == null) {
                continue;
            }
            if (x == Patch.CLEAR) {
                // An optional field cleared by a patch: null on the wire.
                out.putNull(f.name());
                continue;
            }
            if (f.cases() != null) {
                Case c = (Case) x;
                F.CaseType ct = f.cases().get(c.member());
                out.put(f.name(), c.member());
                Map<String, Object> kw = new HashMap<>();
                for (String p : ct.fields().keySet()) {
                    kw.put(p, component(x, p));
                }
                encode(ct.fields(), kw, out, check, clearNulls);
            } else {
                if (check) {
                    Limits.check(f.name(), f.limit(), x);
                }
                out.set(f.name(), Values.toJson(x));
            }
        }
        return out;
    }

    /** The writable components of a model, as {@code fields}. */
    ObjectNode writableFields(M model) {
        Map<String, Object> kw = new HashMap<>();
        for (String p : writable) {
            kw.put(p, component(model, p));
        }
        return encode(decl, kw, JsonNodeFactory.instance.objectNode());
    }

    /**
     * The writable components of a model for {@code updateChecked}'s diff: an optional field
     * that is null is {@code null} on the wire (a cleared field), where {@link #writableFields}
     * leaves it out; a required field that is null is refused.
     */
    ObjectNode writableFieldsClearing(M model) {
        Map<String, Object> kw = new HashMap<>();
        for (String p : writable) {
            Object x = component(model, p);
            F f = decl.get(p);
            if (x == null && f != null && f.required() && f.cases() == null) {
                throw new IllegalArgumentException(tpath + "." + p + " is required: null is not a value of it");
            }
            kw.put(p, x);
        }
        return encode(decl, kw, JsonNodeFactory.instance.objectNode(), true, true);
    }

    /**
     * Refuses a change {@code updateChecked} cannot write: a component that is not writable (a key,
     * the path, a child listing, a masked field) differs between the two models. It was dropped
     * without a word (OliviaDB/oliviadb#339).
     */
    void refuseUnwritableChange(M before, M after) {
        for (RecordComponent c : before.getClass().getRecordComponents()) {
            if (!writable.contains(c.getName())
                    && !java.util.Objects.equals(component(before, c.getName()), component(after, c.getName()))) {
                throw new IllegalArgumentException(tpath + "." + c.getName()
                        + " cannot be changed by an update (a key, a path, a child listing or a field the profile"
                        + " does not show or write); the change would have been dropped");
            }
            if (granted != null
                    && writable.contains(c.getName())
                    && !granted.contains(c.getName())
                    && !java.util.Objects.equals(component(before, c.getName()), component(after, c.getName()))) {
                throw new IllegalArgumentException(tpath + "." + c.getName()
                        + " is not a field the profile lets update (granted: " + String.join(", ", granted)
                        + "); nothing was sent");
            }
        }
    }

    private static final java.util.Set<String> RESERVED = java.util.Set.of(
            "abstract",
            "assert",
            "boolean",
            "break",
            "byte",
            "case",
            "catch",
            "char",
            "class",
            "const",
            "continue",
            "default",
            "do",
            "double",
            "else",
            "enum",
            "extends",
            "final",
            "finally",
            "float",
            "for",
            "goto",
            "if",
            "implements",
            "import",
            "instanceof",
            "int",
            "interface",
            "long",
            "native",
            "new",
            "package",
            "private",
            "protected",
            "public",
            "return",
            "short",
            "static",
            "strictfp",
            "super",
            "switch",
            "synchronized",
            "this",
            "throw",
            "throws",
            "transient",
            "try",
            "void",
            "volatile",
            "while",
            "true",
            "false",
            "null",
            "var",
            "yield",
            "record",
            "sealed",
            "permits",
            "_",
            "key",
            "all",
            "search",
            "patch",
            "type",
            "path",
            "node",
            "isTree",
            "ordinal",
            "member",
            "hashCode",
            "toString",
            "equals",
            "getClass",
            "wait",
            "notify",
            "notifyAll",
            "clone",
            "finalize");

    /**
     * The language's name of a schema name ({@code next_seq} is {@code nextSeq}): camel case, with
     * a trailing {@code _} when it is a keyword or a member of the generated records, as the
     * generator writes record components.
     */
    public static String property(String schemaName) {
        StringBuilder b = new StringBuilder();
        for (String w : schemaName.split("_")) {
            if (!w.isEmpty()) {
                b.append(
                                b.isEmpty()
                                        ? w.substring(0, 1).toLowerCase()
                                        : w.substring(0, 1).toUpperCase())
                        .append(w.substring(1));
            }
        }
        String n = b.toString();
        return RESERVED.contains(n) ? n + "_" : n;
    }

    /**
     * Starts the description of a node type.
     *
     * @param tpath the type path ({@code Customer/Account})
     * @param layout the layout id in the schema the code was generated from
     */
    public static <M> Builder<M> of(String tpath, String layout) {
        return new Builder<>(tpath, layout);
    }

    /** The fields of a variant's case, by the same calls as the type's own. */
    public static final class Fields {
        final Map<String, F> table = new java.util.LinkedHashMap<>();
        final List<Numbered> numbered = new ArrayList<>();
        private final boolean numbering;
        private String last;

        Fields(boolean numbering) {
            this.numbering = numbering;
        }

        private Fields add(int number, String name, FieldType<?> t, boolean required, boolean masked) {
            last = ModelType.property(name);
            table.put(last, masked ? F.of(name, Values.STR, required) : F.of(name, t, required));
            if (numbering) {
                numbered.add(new Numbered(number, name, t.text()));
            }
            return this;
        }

        /** A field every read shows. */
        public Fields field(int number, String name, FieldType<?> type) {
            return add(number, name, type, true, false);
        }

        /** A field a read may leave out (the value is null). */
        public Fields optional(int number, String name, FieldType<?> type) {
            return add(number, name, type, false, false);
        }

        /** A field the profile masks: shown as a string. */
        public Fields masked(int number, String name, FieldType<?> type, boolean required) {
            return add(number, name, type, required, true);
        }

        /** Names the last field's component, when it is not {@link #property} of its name. */
        public Fields component(String property) {
            F f = table.remove(last);
            table.put(property, f);
            last = property;
            return this;
        }
    }

    /** Builds a {@link ModelType}: each field is named once, with its type. */
    public static final class Builder<M> {
        private final String tpath;
        private final String layout;
        private boolean twin;
        private boolean readOnly;
        private boolean autoKey;
        private final Map<String, F> key = new java.util.LinkedHashMap<>();
        private final Map<String, F> shown = new java.util.LinkedHashMap<>();
        private final Map<String, F> declared = new java.util.LinkedHashMap<>();
        private final Map<Integer, Numbered> numbers = new java.util.TreeMap<>();
        private final List<String> writable = new ArrayList<>();
        private List<String> granted;
        private final Map<String, Child> children = new java.util.LinkedHashMap<>();
        private String last;
        private Map<String, F> lastTable;
        private String variant;

        private Builder(String tpath, String layout) {
            this.tpath = tpath;
            this.layout = layout;
        }

        /** A key part (read from the node's key, always present). */
        public Builder<M> key(String name, FieldType<?> type) {
            last = ModelType.property(name);
            lastTable = key;
            key.put(last, F.of(name, type.conv(), true));
            return this;
        }

        /** The last key part is {@code auto per_parent}: the server assigns it (an insert goes to {@code .../+}). */
        public Builder<M> autoKey() {
            autoKey = true;
            return this;
        }

        /** Nodes are twins: an ordinal follows the key in their paths. */
        public Builder<M> twin() {
            twin = true;
            return this;
        }

        /**
         * The type cannot be written by the profile: its write table is what a read shows. (Without
         * this call every declared field can be sent in a patch or a new node.)
         */
        public Builder<M> readOnly() {
            readOnly = true;
            return this;
        }

        /**
         * The fields the profile's update grant lets change, by schema name: {@code updateChecked}
         * refuses a change to any other field before it sends anything (OliviaDB/oliviadb#339).
         */
        public Builder<M> granted(String... names) {
            granted = java.util.Arrays.stream(names).map(ModelType::property).toList();
            return this;
        }

        private Builder<M> add(int number, String name, FieldType<?> t, boolean required, boolean mask, boolean show) {
            String p = ModelType.property(name);
            last = p;
            lastTable = show ? shown : declared;
            F real = F.of(name, t, required);
            if (show) {
                shown.put(p, mask ? F.of(name, Values.STR, required) : real);
                numbers.put(number, new Numbered(number, name, t.text()));
                if (!mask) {
                    writable.add(p);
                }
            }
            declared.put(p, real);
            return this;
        }

        /** A field every read shows and a write may set. */
        public Builder<M> field(int number, String name, FieldType<?> type) {
            return add(number, name, type, true, false, true);
        }

        /** A field a read may leave out (the model's value is null). */
        public Builder<M> optional(int number, String name, FieldType<?> type) {
            return add(number, name, type, false, false, true);
        }

        /** A field the profile masks: a read shows a string, a write cannot send it back. */
        public Builder<M> masked(int number, String name, FieldType<?> type, boolean required) {
            return add(number, name, type, required, true, true);
        }

        /** A field the profile does not show but may write (a new node's field). */
        public Builder<M> hidden(int number, String name, FieldType<?> type) {
            return add(number, name, type, true, false, false);
        }

        /** Names the last field's component, when it is not {@link ModelType#property} of its name. */
        public Builder<M> component(String property) {
            F f = lastTable.remove(last);
            lastTable.put(property, f);
            if (lastTable == shown) {
                declared.put(property, declared.remove(last));
                writable.replaceAll(w -> w.equals(last) ? property : w);
            }
            last = property;
            return this;
        }

        /**
         * A variant's discriminator ({@code members}: {@link FieldType#members}); its cases follow
         * ({@link #caze}).
         */
        public Builder<M> variant(int number, String name, FieldType<?> members, boolean required) {
            add(number, name, members, required, false, true);
            variant = last;
            return this;
        }

        private static F withCase(F f, String member, F.CaseType c) {
            Map<String, F.CaseType> cases = new java.util.LinkedHashMap<>();
            if (f.cases() != null) {
                cases.putAll(f.cases());
            }
            cases.put(member, c);
            return new F(f.name(), f.conv(), f.required(), cases, f.limit());
        }

        /**
         * A case of the last variant: its record class, how the record is made from its fields, and
         * its fields.
         */
        public Builder<M> caze(
                String member,
                Class<?> type,
                java.util.function.Function<Row, Object> make,
                java.util.function.Consumer<Fields> fields) {
            Fields f = new Fields(true);
            fields.accept(f);
            f.numbered.forEach(n -> numbers.put(n.number(), n));
            F.CaseType c = new F.CaseType(type, f.table, make);
            shown.put(variant, withCase(shown.get(variant), member, c));
            declared.put(variant, withCase(declared.get(variant), member, c));
            return this;
        }

        /**
         * A case as a write sends it, when it is another class than a read's (the model's new-node
         * and patch types): its record class and its fields.
         */
        public Builder<M> writeCase(String member, Class<?> type, java.util.function.Consumer<Fields> fields) {
            Fields f = new Fields(false);
            fields.accept(f);
            declared.put(variant, withCase(declared.get(variant), member, new F.CaseType(type, f.table, r -> {
                throw new UnsupportedOperationException("a write case is not read");
            })));
            return this;
        }

        /** A child listing a tree read fills, by the component's name. */
        public Builder<M> child(String component, String type, Supplier<ModelType<?>> model) {
            children.put(component, new Child(type, model));
            return this;
        }

        /** The type, its model made from the decoded values. */
        public ModelType<M> build(Function<Row, M> make) {
            Map<String, F> decl = readOnly ? new java.util.LinkedHashMap<>(shown) : declared;
            return new ModelType<>(
                    tpath,
                    layout,
                    List.copyOf(numbers.values()),
                    new java.util.LinkedHashMap<>(key),
                    twin,
                    new java.util.LinkedHashMap<>(shown),
                    new java.util.LinkedHashMap<>(children),
                    new java.util.LinkedHashMap<>(decl),
                    List.copyOf(writable),
                    granted == null ? null : List.copyOf(granted),
                    autoKey,
                    make);
        }
    }
}
