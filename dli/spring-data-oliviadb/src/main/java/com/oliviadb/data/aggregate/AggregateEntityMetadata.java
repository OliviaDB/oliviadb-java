// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.aggregate;

import java.lang.annotation.Annotation;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAccessor;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.data.annotation.CreatedBy;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedBy;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.annotation.Version;
import org.springframework.data.auditing.DateTimeProvider;
import org.springframework.data.domain.AuditorAware;
import org.springframework.data.domain.Persistable;
import org.springframework.util.ClassUtils;

/**
 * Inspects an aggregate root type for Spring Data {@link Version} optimistic locking and auditing
 * metadata ({@link CreatedDate}, {@link LastModifiedDate}, {@link CreatedBy}, {@link
 * LastModifiedBy}), supporting both immutable Java records and mutable classes.
 *
 * <p>References: Spring Data Commons Reference, "Object Mapping Fundamentals" (Optimistic Locking
 * with {@code @Version}) and "Auditing" ({@code @CreatedDate}, {@code @LastModifiedDate}, {@code
 * @CreatedBy}, {@code @LastModifiedBy}, {@link AuditorAware}).
 */
final class AggregateEntityMetadata<M> {
    private final Class<M> modelType;
    private final boolean record;
    private final RecordComponent[] components;
    private final Constructor<M> canonicalConstructor;
    private final Property versionProperty;
    private final List<Property> createdDateProperties;
    private final List<Property> lastModifiedDateProperties;
    private final List<Property> createdByProperties;
    private final List<Property> lastModifiedByProperties;

    private record Property(String name, Class<?> type, int componentIndex, Field field, Method accessor) {
        Object get(Object target) {
            try {
                if (accessor != null) {
                    return accessor.invoke(target);
                }
                return field.get(target);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("failed to read property " + name + " on " + target.getClass(), e);
            }
        }

        void setField(Object target, Object value) {
            try {
                field.set(target, value);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("failed to write property " + name + " on " + target.getClass(), e);
            }
        }
    }

    private AggregateEntityMetadata(
            Class<M> modelType,
            boolean record,
            RecordComponent[] components,
            Constructor<M> canonicalConstructor,
            Property versionProperty,
            List<Property> createdDateProperties,
            List<Property> lastModifiedDateProperties,
            List<Property> createdByProperties,
            List<Property> lastModifiedByProperties) {
        this.modelType = modelType;
        this.record = record;
        this.components = components;
        this.canonicalConstructor = canonicalConstructor;
        this.versionProperty = versionProperty;
        this.createdDateProperties = createdDateProperties;
        this.lastModifiedDateProperties = lastModifiedDateProperties;
        this.createdByProperties = createdByProperties;
        this.lastModifiedByProperties = lastModifiedByProperties;
    }

    static <M> AggregateEntityMetadata<M> inspect(Class<M> modelType) {
        Property version = null;
        List<Property> createdDate = new ArrayList<>();
        List<Property> lastModifiedDate = new ArrayList<>();
        List<Property> createdBy = new ArrayList<>();
        List<Property> lastModifiedBy = new ArrayList<>();

        if (modelType.isRecord()) {
            RecordComponent[] comps = modelType.getRecordComponents();
            Class<?>[] paramTypes = new Class<?>[comps.length];
            for (int i = 0; i < comps.length; i++) {
                RecordComponent rc = comps[i];
                paramTypes[i] = rc.getType();
                Method accessor = rc.getAccessor();
                accessor.setAccessible(true);
                Field backing = declaredField(modelType, rc.getName());
                Property prop = new Property(rc.getName(), rc.getType(), i, backing, accessor);
                if (hasAnnotation(rc, backing, accessor, Version.class)) {
                    if (version != null) {
                        throw new IllegalArgumentException(
                                modelType.getName() + ": multiple @Version properties are not supported");
                    }
                    validateVersionType(modelType, prop);
                    version = prop;
                }
                if (hasAnnotation(rc, backing, accessor, CreatedDate.class)) {
                    validateTemporalType(modelType, prop, "@CreatedDate");
                    createdDate.add(prop);
                }
                if (hasAnnotation(rc, backing, accessor, LastModifiedDate.class)) {
                    validateTemporalType(modelType, prop, "@LastModifiedDate");
                    lastModifiedDate.add(prop);
                }
                if (hasAnnotation(rc, backing, accessor, CreatedBy.class)) {
                    createdBy.add(prop);
                }
                if (hasAnnotation(rc, backing, accessor, LastModifiedBy.class)) {
                    lastModifiedBy.add(prop);
                }
            }
            Constructor<M> ctor;
            try {
                ctor = modelType.getDeclaredConstructor(paramTypes);
                ctor.setAccessible(true);
            } catch (NoSuchMethodException e) {
                throw new IllegalStateException("record canonical constructor not found for " + modelType.getName(), e);
            }
            return new AggregateEntityMetadata<>(
                    modelType,
                    true,
                    comps,
                    ctor,
                    version,
                    List.copyOf(createdDate),
                    List.copyOf(lastModifiedDate),
                    List.copyOf(createdBy),
                    List.copyOf(lastModifiedBy));
        }

        for (Class<?> c = modelType; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                Method getter = findGetter(c, field);
                boolean isVersion = hasAnnotation(null, field, getter, Version.class);
                boolean isCreatedDate = hasAnnotation(null, field, getter, CreatedDate.class);
                boolean isLastModifiedDate = hasAnnotation(null, field, getter, LastModifiedDate.class);
                boolean isCreatedBy = hasAnnotation(null, field, getter, CreatedBy.class);
                boolean isLastModifiedBy = hasAnnotation(null, field, getter, LastModifiedBy.class);
                if (!(isVersion || isCreatedDate || isLastModifiedDate || isCreatedBy || isLastModifiedBy)) {
                    continue;
                }
                field.setAccessible(true);
                Property prop = new Property(field.getName(), field.getType(), -1, field, null);
                if (isVersion) {
                    if (version != null) {
                        throw new IllegalArgumentException(
                                modelType.getName() + ": multiple @Version properties are not supported");
                    }
                    validateVersionType(modelType, prop);
                    version = prop;
                }
                if (isCreatedDate) {
                    validateTemporalType(modelType, prop, "@CreatedDate");
                    createdDate.add(prop);
                }
                if (isLastModifiedDate) {
                    validateTemporalType(modelType, prop, "@LastModifiedDate");
                    lastModifiedDate.add(prop);
                }
                if (isCreatedBy) {
                    createdBy.add(prop);
                }
                if (isLastModifiedBy) {
                    lastModifiedBy.add(prop);
                }
            }
        }
        return new AggregateEntityMetadata<>(
                modelType,
                false,
                new RecordComponent[0],
                null,
                version,
                List.copyOf(createdDate),
                List.copyOf(lastModifiedDate),
                List.copyOf(createdBy),
                List.copyOf(lastModifiedBy));
    }

    private static Field declaredField(Class<?> type, String name) {
        try {
            Field f = type.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        } catch (NoSuchFieldException ignored) {
            return null;
        }
    }

    private static Method findGetter(Class<?> type, Field field) {
        String name = field.getName();
        String cap = Character.toUpperCase(name.charAt(0)) + name.substring(1);
        for (String candidate : List.of("get" + cap, name)) {
            try {
                Method m = type.getDeclaredMethod(candidate);
                if (m.getParameterCount() == 0) {
                    m.setAccessible(true);
                    return m;
                }
            } catch (NoSuchMethodException ignored) {
                // try next candidate
            }
        }
        return null;
    }

    private static boolean hasAnnotation(
            RecordComponent rc, Field field, Method accessor, Class<? extends Annotation> annotation) {
        return (rc != null && rc.isAnnotationPresent(annotation))
                || (field != null && field.isAnnotationPresent(annotation))
                || (accessor != null && accessor.isAnnotationPresent(annotation));
    }

    private static void validateVersionType(Class<?> modelType, Property prop) {
        if (prop.type() != Long.class && prop.type() != long.class) {
            throw new IllegalArgumentException(modelType.getName() + "." + prop.name()
                    + ": @Version property must be Long or long (OliviaDB node versions are 64-bit commit numbers), not "
                    + prop.type().getName());
        }
    }

    private static void validateTemporalType(Class<?> modelType, Property prop, String annotationName) {
        Class<?> t = prop.type();
        if (t != Instant.class
                && t != LocalDate.class
                && t != LocalDateTime.class
                && t != OffsetDateTime.class
                && t != ZonedDateTime.class
                && t != Long.class
                && t != long.class
                && t != String.class) {
            throw new IllegalArgumentException(modelType.getName() + "." + prop.name() + ": " + annotationName
                    + " does not support type " + t.getName());
        }
    }

    boolean hasVersion() {
        return versionProperty != null;
    }

    boolean hasAuditing() {
        return !createdDateProperties.isEmpty()
                || !lastModifiedDateProperties.isEmpty()
                || !createdByProperties.isEmpty()
                || !lastModifiedByProperties.isEmpty();
    }

    /**
     * Reads the entity's {@code @Version} value for optimistic locking ({@code unchangedSince}).
     * Returns {@code null} when there is no {@code @Version} property, or when a boxed {@code Long}
     * is {@code null} or a primitive {@code long} is {@code <= 0} (new entity).
     */
    Long readVersion(M entity) {
        if (versionProperty == null) {
            return null;
        }
        Object raw = versionProperty.get(entity);
        if (raw == null) {
            return null;
        }
        long value = ((Long) raw).longValue();
        if (versionProperty.type() == long.class && value <= 0L) {
            return null;
        }
        return value;
    }

    /** Returns an instance with its {@code @Version} property populated with {@code version}. */
    M withVersion(M entity, long version) {
        if (versionProperty == null || entity == null) {
            return entity;
        }
        return applyUpdates(entity, Map.of(versionProperty, version));
    }

    /**
     * Determines whether the entity is being created for auditing: checks {@link Persistable}, then
     * {@link Version} (null or {@code <= 0}), then whether any {@code @CreatedDate}/{@code
     * @CreatedBy} property is already populated.
     */
    boolean isNew(M entity) {
        if (entity instanceof Persistable<?> persistable) {
            return persistable.isNew();
        }
        if (versionProperty != null) {
            return readVersion(entity) == null;
        }
        if (!createdDateProperties.isEmpty() || !createdByProperties.isEmpty()) {
            for (Property p : createdDateProperties) {
                Object value = p.get(entity);
                if (value != null && !(p.type() == long.class && ((Long) value).longValue() == 0L)) {
                    return false;
                }
            }
            for (Property p : createdByProperties) {
                if (p.get(entity) != null) {
                    return false;
                }
            }
            return true;
        }
        return true;
    }

    /**
     * Populates {@code @CreatedDate}, {@code @CreatedBy} (when new) and {@code @LastModifiedDate},
     * {@code @LastModifiedBy} (always) using the configured {@link AuditorAware} and {@link
     * DateTimeProvider}.
     */
    M applyAuditing(M entity, AuditorAware<?> auditorAware, DateTimeProvider dateTimeProvider) {
        if (!hasAuditing()) {
            return entity;
        }
        boolean creating = isNew(entity);
        Instant now = null;
        Optional<?> auditor = null;
        Map<Property, Object> updates = new LinkedHashMap<>();

        if (creating && !createdDateProperties.isEmpty()) {
            now = currentInstant(dateTimeProvider);
            for (Property p : createdDateProperties) {
                updates.put(p, convertTemporal(now, p.type()));
            }
        }
        if (!lastModifiedDateProperties.isEmpty()) {
            if (now == null) {
                now = currentInstant(dateTimeProvider);
            }
            for (Property p : lastModifiedDateProperties) {
                updates.put(p, convertTemporal(now, p.type()));
            }
        }
        if (creating && !createdByProperties.isEmpty()) {
            auditor = currentAuditor(auditorAware);
            if (auditor.isPresent()) {
                for (Property p : createdByProperties) {
                    updates.put(p, checkAuditor(p, auditor.get()));
                }
            }
        }
        if (!lastModifiedByProperties.isEmpty()) {
            if (auditor == null) {
                auditor = currentAuditor(auditorAware);
            }
            if (auditor.isPresent()) {
                for (Property p : lastModifiedByProperties) {
                    updates.put(p, checkAuditor(p, auditor.get()));
                }
            }
        }
        return updates.isEmpty() ? entity : applyUpdates(entity, updates);
    }

    private static Instant currentInstant(DateTimeProvider provider) {
        if (provider == null) {
            return Instant.now();
        }
        Optional<TemporalAccessor> supplied = provider.getNow();
        if (supplied.isEmpty()) {
            return Instant.now();
        }
        TemporalAccessor t = supplied.get();
        if (t instanceof Instant i) {
            return i;
        }
        if (t instanceof OffsetDateTime o) {
            return o.toInstant();
        }
        if (t instanceof ZonedDateTime z) {
            return z.toInstant();
        }
        if (t instanceof LocalDateTime l) {
            return l.toInstant(ZoneOffset.UTC);
        }
        if (t instanceof LocalDate d) {
            return d.atStartOfDay().toInstant(ZoneOffset.UTC);
        }
        return Instant.from(t);
    }

    private static Object convertTemporal(Instant now, Class<?> target) {
        if (target == Instant.class) {
            return now;
        }
        if (target == LocalDate.class) {
            return LocalDate.ofInstant(now, ZoneOffset.UTC);
        }
        if (target == LocalDateTime.class) {
            return LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        }
        if (target == OffsetDateTime.class) {
            return now.atOffset(ZoneOffset.UTC);
        }
        if (target == ZonedDateTime.class) {
            return now.atZone(ZoneOffset.UTC);
        }
        if (target == Long.class || target == long.class) {
            return now.toEpochMilli();
        }
        if (target == String.class) {
            return now.toString();
        }
        throw new IllegalArgumentException("unsupported audit temporal type: " + target.getName());
    }

    private static Optional<?> currentAuditor(AuditorAware<?> auditorAware) {
        return auditorAware == null ? Optional.empty() : auditorAware.getCurrentAuditor();
    }

    private Object checkAuditor(Property p, Object value) {
        if (!ClassUtils.resolvePrimitiveIfNecessary(p.type()).isInstance(value)) {
            throw new IllegalArgumentException(modelType.getName() + "." + p.name() + ": AuditorAware returned "
                    + value.getClass().getName() + ", expected " + p.type().getName());
        }
        return value;
    }

    private M applyUpdates(M entity, Map<Property, Object> updates) {
        if (record) {
            Object[] args = new Object[components.length];
            for (int i = 0; i < components.length; i++) {
                try {
                    args[i] = components[i].getAccessor().invoke(entity);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("failed to copy record component " + components[i].getName(), e);
                }
            }
            for (var entry : updates.entrySet()) {
                args[entry.getKey().componentIndex()] = entry.getValue();
            }
            try {
                return canonicalConstructor.newInstance(args);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("failed to instantiate updated record " + modelType.getName(), e);
            }
        }
        for (var entry : updates.entrySet()) {
            entry.getKey().setField(entity, entry.getValue());
        }
        return entity;
    }
}
