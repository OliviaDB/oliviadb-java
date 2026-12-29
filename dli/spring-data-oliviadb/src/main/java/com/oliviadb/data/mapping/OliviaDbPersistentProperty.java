// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.mapping;

import com.oliviadb.data.Child;
import com.oliviadb.data.Indexed;
import com.oliviadb.dli.mapping.Field;
import com.oliviadb.dli.mapping.Key;
import com.oliviadb.dli.mapping.When;
import org.springframework.data.mapping.Association;
import org.springframework.data.mapping.PersistentEntity;
import org.springframework.data.mapping.model.AnnotationBasedPersistentProperty;
import org.springframework.data.mapping.model.Property;
import org.springframework.data.mapping.model.SimpleTypeHolder;

/**
 * A property of a segment type: a field at a fixed place in the segment ({@link Field}), the
 * sequence field ({@link Key}, the identifier), or a collection of dependent segments
 * ({@link Child}).
 */
public class OliviaDbPersistentProperty extends AnnotationBasedPersistentProperty<OliviaDbPersistentProperty> {
    /** Creates property metadata for one Java property on an {@link OliviaDbPersistentEntity}. */
    public OliviaDbPersistentProperty(
            Property property, PersistentEntity<?, OliviaDbPersistentProperty> owner, SimpleTypeHolder types) {
        super(property, owner, types);
    }

    /** The field's place and encoding, or null for a child collection. */
    public Field field() {
        return findAnnotation(Field.class);
    }

    /** The field's name: its {@link Field#name()} (a DBD field or copybook item), else the property name. */
    public String fieldName() {
        Field f = field();
        return f == null || f.name().isEmpty() ? getName() : f.name();
    }

    /** The DBD name of the sequence field, for qualified SSAs. */
    public String keyFieldName() {
        Key k = findAnnotation(Key.class);
        return k != null && !k.value().isEmpty() ? k.value() : fieldName();
    }

    /** Returns the {@code @When} variant discriminator annotation, or {@code null} if unconditional. */
    public When when() {
        return findAnnotation(When.class);
    }

    /** Returns the {@code @Indexed} secondary-index annotation, or {@code null} if unindexed. */
    public Indexed indexed() {
        return findAnnotation(Indexed.class);
    }

    /** Returns {@code true} if this property represents a {@code @Child} segment collection. */
    public boolean isChild() {
        return isAnnotationPresent(Child.class);
    }

    @Override
    public boolean isIdProperty() {
        return isAnnotationPresent(Key.class);
    }

    @Override
    public boolean isTransient() {
        return field() == null && !isChild();
    }

    @Override
    public boolean isEntity() {
        return isChild();
    }

    @Override
    protected Association<OliviaDbPersistentProperty> createAssociation() {
        return null;
    }
}
