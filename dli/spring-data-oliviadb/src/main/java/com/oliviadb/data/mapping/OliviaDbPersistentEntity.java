// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.mapping;

import com.oliviadb.data.layout.EntityLayout;
import com.oliviadb.data.layout.SegmentLayout;
import com.oliviadb.dli.Runtime;
import com.oliviadb.dli.mapping.Segment;
import java.util.ArrayList;
import java.util.List;
import org.springframework.data.core.TypeInformation;
import org.springframework.data.mapping.MappingException;
import org.springframework.data.mapping.model.BasicPersistentEntity;

/**
 * A segment type: its name, database, length, parent type, field properties and child
 * collections. The Java class plays the part of a copybook: it defines the record layout
 * ({@link #layout}).
 */
public class OliviaDbPersistentEntity<T> extends BasicPersistentEntity<T, OliviaDbPersistentProperty> {
    private final Segment segment;
    private Class<?> parent;
    private String inherited;
    private final java.util.Map<Runtime, EntityLayout> layouts = new java.util.concurrent.ConcurrentHashMap<>();

    /** Creates entity metadata inspecting {@code @Segment} annotations on {@code type}. */
    public OliviaDbPersistentEntity(TypeInformation<T> type) {
        super(type);
        this.segment = type.getType().getAnnotation(Segment.class);
        if (segment != null && segment.parent() != Void.class) {
            parent = segment.parent();
        }
    }

    /** Returns {@code true} if the entity type is annotated with {@code @Segment}. */
    public boolean isSegment() {
        return segment != null;
    }

    private Segment seg() {
        if (segment == null) {
            throw new MappingException(getType().getName() + " has no @Segment");
        }
        return segment;
    }

    /** The segment name (SEGM NAME=). */
    public String segmentName() {
        return seg().name();
    }

    /** The DBD name; for a dependent that does not name one, its parent's (once it is known as a {@code @Child}). */
    public String database() {
        String d = seg().database();
        return d.isEmpty() && inherited != null ? inherited : d;
    }

    void inheritDatabase(String db) {
        if (seg().database().isEmpty() && !db.isEmpty()) {
            inherited = db;
            layouts.clear();
        }
    }

    /** The segment's length in bytes. */
    public int length() {
        return layout(Runtime.EBCDIC).length();
    }

    /** The parent segment type, or null for a root. */
    public Class<?> parentType() {
        return parent;
    }

    void parentType(Class<?> p) {
        if (parent != null && parent != p) {
            throw new MappingException(getType().getName() + ": @Segment names parent " + parent.getSimpleName()
                    + ", but it is a @Child of " + p.getSimpleName());
        }
        parent = p;
    }

    /** Returns {@code true} if this segment has no parent segment (is a root segment). */
    public boolean isRoot() {
        return parent == null;
    }

    /** Field properties in declaration order. */
    public List<OliviaDbPersistentProperty> fields() {
        List<OliviaDbPersistentProperty> out = new ArrayList<>();
        doWithProperties((OliviaDbPersistentProperty p) -> {
            if (p.field() != null) {
                out.add(p);
            }
        });
        return out;
    }

    /** Child collection properties in declaration order. */
    public List<OliviaDbPersistentProperty> children() {
        List<OliviaDbPersistentProperty> out = new ArrayList<>();
        doWithProperties((OliviaDbPersistentProperty p) -> {
            if (p.isChild()) {
                out.add(p);
            }
        });
        return out;
    }

    /** The record layout this type defines in a runtime (character set, byte order). */
    public SegmentLayout layout(Runtime rt) {
        return layouts.computeIfAbsent(rt, r -> EntityLayout.of(this, r));
    }

    @Override
    public void verify() {
        super.verify();
        if (segment == null) {
            return;
        }
        layout(Runtime.EBCDIC);
        OliviaDbPersistentProperty id = getIdProperty();
        if (id != null && id.field() == null) {
            throw new MappingException(getType().getName() + "." + id.getName() + ": @Key needs @Field");
        }
    }
}
