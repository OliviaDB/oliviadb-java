// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

import com.oliviadb.client.internal.Variants;
import com.oliviadb.client.schema.Aggregate;
import com.oliviadb.client.schema.Case;
import com.oliviadb.client.schema.Child;
import com.oliviadb.client.schema.ChildCollection;
import com.oliviadb.client.schema.Discriminator;
import com.oliviadb.client.schema.EntityVersion;
import com.oliviadb.client.schema.Index;
import com.oliviadb.client.schema.Key;
import com.oliviadb.client.schema.Projection;
import com.oliviadb.client.v2.Version;
import java.lang.reflect.Constructor;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/** What the marks of one class say. */
final class Info {
    /** A field or key part the class declares. */
    record Prop(
            String name,
            boolean key,
            boolean optional,
            boolean wrapped,
            Class<?> type,
            Function<com.fasterxml.jackson.databind.JsonNode, Object> decode,
            java.lang.reflect.Field field) {
        /** The value of the object, an {@code Optional} unwrapped. */
        Object of(Object entity) {
            Object v = Reflect.get(field, entity);
            return v instanceof Optional<?> o ? o.orElse(null) : v;
        }

        /** The value as the member holds it. */
        Object held(Object value) {
            return wrapped ? Optional.ofNullable(value) : value;
        }
    }

    record Collection(String name, Class<?> child, java.lang.reflect.Field field) {}

    final Class<?> cls;
    /** The class that declares the node: {@code cls}, or what {@code cls} is a projection of. */
    final Class<?> base;

    final boolean projection;
    /** Whether {@code rows} rules of the key's profile apply to the type, as the data catalog says. */
    volatile boolean rows;
    /** Whether the class is still to be checked against the profile, at its first use. */
    volatile boolean pending;

    final String name;
    /** The type's path, {@code Customer/Order}. */
    final String path;
    /** The parent's class, null for a root. */
    final Class<?> parent;
    /** Whether several nodes may share the key (or there is none), so that the server's ordinal names one. */
    private final boolean mayShare;

    final Map<String, Prop> props = new LinkedHashMap<>();
    /** The key parts of the node in the order of the schema, whether {@code cls} declares them or not. */
    final List<Prop> keys;

    final Map<String, Collection> children = new LinkedHashMap<>();
    java.lang.reflect.Field version;

    final Map<String, Class<? extends RuntimeException>> conditions = new LinkedHashMap<>();
    /** The declared conditions on the result (their text starts with {@code after }). */
    final java.util.Set<String> resultConditions = new java.util.HashSet<>();

    final List<Index> indexes;
    final Class<? extends RuntimeException> notFound;
    final Class<? extends RuntimeException> alreadyExists;
    private final Constructor<?> constructor;

    /** Variants (1.5): the discriminator, or null. */
    final String disc;
    /** The info of the node's type when this is one of its case classes, else null. */
    final Info root;
    /** The members a case class stands for; none for the unknown case. */
    final List<String> members;
    /** Of the node's type: the case classes by member, and the unknown case. */
    final Map<String, Info> cases = new LinkedHashMap<>();

    Info fallback;

    static Class<?> baseOf(Class<?> c) {
        Projection p = c.getAnnotation(Projection.class);
        return p == null ? c : p.value();
    }

    Info(Class<?> cls, Info of) {
        this(cls, of, null);
    }

    /** A case class of {@code root}. */
    static Info ofCase(Class<?> cls, Info root) {
        return new Info(cls, null, root);
    }

    private Info(Class<?> cls, Info of, Info root) {
        this.cls = cls;
        this.root = root;
        this.members = java.util.Arrays.stream(cls.getAnnotationsByType(Case.class))
                .map(Case::name)
                .toList();
        this.base = root != null ? root.cls : of == null ? cls : of.base;
        this.projection = of != null;
        Aggregate a = base.getAnnotation(Aggregate.class);
        Child c = base.getAnnotation(Child.class);
        if ((a == null) == (c == null)) {
            throw new IllegalArgumentException(
                    base.getSimpleName() + ": mark it with @Aggregate or @Child, one of them");
        }
        String n = a != null ? a.name() : c.name();
        this.name = n.isEmpty() ? base.getSimpleName() : n;
        this.parent = c == null ? null : c.parent();
        this.mayShare = c == null ? a.duplicate() : !c.unique();
        this.path = c == null ? name : typePath(c.parent()) + "/" + name;
        this.notFound = declared(a != null ? a.notFound() : c.notFound());
        this.alreadyExists = declared(a != null ? a.alreadyExists() : c.alreadyExists());
        this.indexes = List.of(base.getAnnotationsByType(Index.class));
        indexes.forEach(i -> declared(i.raises()));
        for (var cond : base.getAnnotationsByType(com.oliviadb.client.schema.Condition.class)) {
            conditions.put(cond.name(), declared(cond.raises()));
            if (cond.value().stripLeading().startsWith("after ")) {
                resultConditions.add(cond.name());
            }
        }
        this.disc = of != null ? null : Variants.discriminator(base);
        members(of);
        this.keys = of != null
                ? of.keys
                : root != null
                        // Of records under an interface each case has its own members: the case's, not the first's.
                        ? root.keys.stream().map(k -> props.get(k.name())).toList()
                        : props.values().stream().filter(Prop::key).toList();
        this.constructor = disc != null && root == null
                ? null
                : cls.isRecord() ? Reflect.canonical(cls) : Reflect.noArguments(cls);
    }

    boolean twins() {
        return keys.isEmpty() || mayShare;
    }

    private static String typePath(Class<?> c) {
        Aggregate a = c.getAnnotation(Aggregate.class);
        Child ch = c.getAnnotation(Child.class);
        String n = a != null ? a.name() : ch != null ? ch.name() : "";
        String own = n.isEmpty() ? c.getSimpleName() : n;
        return ch == null ? own : typePath(ch.parent()) + "/" + own;
    }

    /** The exception class a mark names, checked for its constructor; null for the default. */
    private static Class<? extends RuntimeException> declared(Class<? extends RuntimeException> e) {
        if (e == RuntimeException.class) {
            return null;
        }
        exception(e);
        return e;
    }

    static Constructor<?> exception(Class<? extends RuntimeException> e) {
        try {
            Constructor<?> k = e.getDeclaredConstructor(Refusal.class);
            if (!k.trySetAccessible()) {
                throw new IllegalArgumentException(e.getName() + ": open its package to com.oliviadb.client");
            }
            return k;
        } catch (NoSuchMethodException x) {
            throw new IllegalArgumentException(e.getSimpleName() + " needs a constructor from Refusal");
        }
    }

    private void members(Info of) {
        List<java.lang.reflect.Field> fields = new ArrayList<>();
        for (var f : disc != null && root == null ? Variants.common(cls) : Variants.fields(cls)) {
            fields.add(Reflect.field(f.getDeclaringClass(), f.getName()));
        }
        for (var f : fields) {
            String where = cls.getSimpleName() + "." + f.getName();
            if (f.isAnnotationPresent(ChildCollection.class)) {
                if (f.getType() != Children.class
                        || !(f.getGenericType() instanceof ParameterizedType p
                                && p.getActualTypeArguments()[0] instanceof Class<?> child)) {
                    throw new IllegalArgumentException(where + ": a @ChildCollection is Children<Child>");
                }
                children.put(f.getName(), new Collection(f.getName(), child, f));
                continue;
            }
            if (f.isAnnotationPresent(EntityVersion.class)) {
                if (f.getType() != Version.class) {
                    throw new IllegalArgumentException(where + ": @EntityVersion is a " + Version.class.getName());
                }
                version = f;
                continue;
            }
            if (f.isAnnotationPresent(Discriminator.class)) {
                if (disc == null
                        || !f.getName().equals(disc)
                        || f.getType() != String.class && !f.getType().isEnum()) {
                    throw new IllegalArgumentException(
                            where + ": @Discriminator is the String or enum named as the type's discriminator");
                }
                props.put(
                        f.getName(),
                        new Prop(
                                f.getName(),
                                false,
                                false,
                                false,
                                f.getType(),
                                Codecs.decoder(f.getType(), f.getGenericType(), where),
                                f));
                continue;
            }
            Key key = f.getAnnotation(Key.class);
            var field = f.getAnnotation(com.oliviadb.client.schema.Field.class);
            if (key == null && field == null) {
                throw new IllegalArgumentException(
                        where + ": mark it @Key, @Field, @ChildCollection or @EntityVersion");
            }
            Class<?> type = f.getType();
            java.lang.reflect.Type generic = f.getGenericType();
            boolean wrapped = type == Optional.class;
            if (wrapped) {
                generic = ((ParameterizedType) generic).getActualTypeArguments()[0];
                type = generic instanceof ParameterizedType p ? (Class<?>) p.getRawType() : (Class<?>) generic;
            }
            Prop declared = null;
            if (of != null) {
                declared = of.props.get(f.getName());
                if (declared == null) {
                    throw new IllegalArgumentException(where + ": not a field of " + base.getSimpleName());
                }
            }
            boolean isKey = declared != null ? declared.key() : key != null;
            boolean optional = declared != null ? declared.optional() : wrapped || field != null && field.optional();
            props.put(
                    f.getName(),
                    new Prop(f.getName(), isKey, optional, wrapped, type, Codecs.decoder(type, generic, where), f));
        }
    }

    /** The info of the node's type: this, but of a case class. */
    Info node() {
        return root != null ? root : this;
    }

    /** Whether {@code c} is one of the case classes of this node's type. */
    boolean isCase(Class<?> c) {
        return cases.values().stream().anyMatch(i -> i.cls == c) || fallback != null && fallback.cls == c;
    }

    /** Whether {@code name} is a field the discriminator's cases add. */
    boolean ofCaseOnly(String name) {
        return root != null && !root.props.containsKey(name);
    }

    /** Whether the handle names a field of this class. */
    boolean owns(Field<?, ?> f) {
        return (f.owner() == cls || root != null && f.owner() == root.cls && root.props.containsKey(f.name()))
                && props.containsKey(f.name());
    }

    Prop prop(String name) {
        Prop p = props.get(name);
        if (p == null) {
            throw new IllegalArgumentException(cls.getSimpleName() + " has no field " + name);
        }
        return p;
    }

    /** The key of one node from the parts the caller gave. */
    List<Object> keyValues(Object[] parts) {
        if (parts.length != keys.size()) {
            throw new IllegalArgumentException(
                    cls.getSimpleName() + ": its key has " + keys.size() + " part(s), not " + parts.length);
        }
        for (int i = 0; i < parts.length; i++) {
            Class<?> want = Codecs.boxed(keys.get(i).type());
            if (!want.isInstance(parts[i])) {
                throw new IllegalArgumentException(cls.getSimpleName() + "."
                        + keys.get(i).name() + ": a " + want.getSimpleName() + ", not "
                        + (parts[i] == null ? "null" : parts[i].getClass().getSimpleName()));
            }
        }
        return List.of(parts);
    }

    /** An object of the class from the values of its members; a member left out is null. */
    Object build(Map<String, Object> values, Version at, Map<String, Children<?>> fetched) {
        Map<String, Object> all = new java.util.HashMap<>();
        values.forEach((k, v) -> all.put(k, props.get(k).held(v)));
        if (version != null) {
            all.put(version.getName(), at);
        }
        all.putAll(fetched);
        if (cls.isRecord()) {
            RecordComponent[] rc = cls.getRecordComponents();
            Object[] args = new Object[rc.length];
            for (int i = 0; i < rc.length; i++) {
                args[i] = all.get(rc[i].getName());
            }
            return Reflect.create(constructor, args);
        }
        Object o = Reflect.create(constructor);
        all.forEach((k, v) -> Reflect.set(member(k), o, v));
        return o;
    }

    private java.lang.reflect.Field member(String name) {
        Prop p = props.get(name);
        if (p != null) {
            return p.field();
        }
        Collection c = children.get(name);
        return c != null ? c.field() : version;
    }
}
