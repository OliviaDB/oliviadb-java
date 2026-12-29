// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.mapping;

import java.util.List;
import java.util.Optional;
import org.springframework.data.core.TypeInformation;
import org.springframework.data.mapping.MappingException;
import org.springframework.data.mapping.context.AbstractMappingContext;
import org.springframework.data.mapping.model.Property;
import org.springframework.data.mapping.model.SimpleTypeHolder;

/**
 * The segment types of the application: {@code @Segment} classes or records, their
 * {@code @Field}s and {@code @Child} collections. A child collection's element type gets
 * the owning type as its parent.
 */
public class OliviaDbMappingContext
        extends AbstractMappingContext<OliviaDbPersistentEntity<?>, OliviaDbPersistentProperty> {
    /** Creates a mapping context treating {@link java.math.BigDecimal} and {@code byte[]} as simple field types. */
    public OliviaDbMappingContext() {
        setSimpleTypeHolder(new SimpleTypeHolder(java.util.Set.of(java.math.BigDecimal.class, byte[].class), true));
    }

    @Override
    protected <T> OliviaDbPersistentEntity<?> createPersistentEntity(TypeInformation<T> type) {
        return new OliviaDbPersistentEntity<>(type);
    }

    @Override
    protected OliviaDbPersistentProperty createPersistentProperty(
            Property property, OliviaDbPersistentEntity<?> owner, SimpleTypeHolder types) {
        return new OliviaDbPersistentProperty(property, owner, types);
    }

    @Override
    protected Optional<OliviaDbPersistentEntity<?>> addPersistentEntity(TypeInformation<?> type) {
        Optional<OliviaDbPersistentEntity<?>> e = super.addPersistentEntity(type);
        e.ifPresent(this::linkChildren);
        return e;
    }

    private void linkChildren(OliviaDbPersistentEntity<?> owner) {
        if (!owner.isSegment()) {
            return;
        }
        for (OliviaDbPersistentProperty p : owner.children()) {
            if (!List.class.isAssignableFrom(p.getType())) {
                throw new MappingException(
                        owner.getType().getName() + "." + p.getName() + ": a @Child property must be a List");
            }
            OliviaDbPersistentEntity<?> c = getRequiredPersistentEntity(p.getActualType());
            if (!c.isSegment()) {
                throw new MappingException(owner.getType().getName() + "." + p.getName() + ": "
                        + p.getActualType().getName() + " has no @Segment");
            }
            c.parentType(owner.getType());
        }
        propagate(owner);
    }

    /** Dependents that name no database take their parent's, down the tree. */
    private void propagate(OliviaDbPersistentEntity<?> e) {
        for (OliviaDbPersistentProperty p : e.children()) {
            OliviaDbPersistentEntity<?> c = getRequiredPersistentEntity(p.getActualType());
            c.inheritDatabase(e.database());
            propagate(c);
        }
    }

    /** The root segment type of a segment type's aggregate. */
    public OliviaDbPersistentEntity<?> root(OliviaDbPersistentEntity<?> e) {
        while (e.parentType() != null) {
            e = getRequiredPersistentEntity(e.parentType());
        }
        return e;
    }

    /** The DBD name of a segment type: its own, else its root's. */
    public String database(OliviaDbPersistentEntity<?> e) {
        String d = e.database();
        if (!d.isEmpty()) {
            return d;
        }
        String r = root(e).database();
        if (r.isEmpty()) {
            throw new MappingException(root(e).getType().getName() + ": @Segment of an aggregate root needs database=");
        }
        return r;
    }
}
