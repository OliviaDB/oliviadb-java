// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** A read by an index: the fields that name it and the values for them. */
record Lookup(List<String> by, List<String> key) {
    static Lookup index(Info info, List<? extends Field<?, ?>> fields, List<?> values) {
        if (values.size() != fields.size() && values.size() != fields.size() - 1) {
            throw new IllegalArgumentException(
                    "give a value for each field of the index, or for all but the last: " + fields);
        }
        List<String> by = new ArrayList<>();
        for (Field<?, ?> f : fields) {
            if (!info.owns(f)) {
                throw new IllegalArgumentException(f + " is not a field of " + info.cls.getSimpleName());
            }
            by.add(f.name());
        }
        List<String> key = new ArrayList<>();
        for (Object v : values) {
            if (v == null) {
                throw new IllegalArgumentException("an index is not asked for an absent value: " + fields);
            }
            var wire = Codecs.wire(v);
            key.add(wire.isTextual() ? wire.textValue() : wire.asText());
        }
        return new Lookup(by, key);
    }

    static Optional<Object> find(EntityDb db, Info info, List<? extends Field<?, ?>> fields, List<?> values, Tx txn) {
        Lookup l = index(info, fields, values);
        if (values.size() != fields.size()) {
            throw new IllegalArgumentException("findBy takes a value for each field of the index");
        }
        for (var i : info.indexes) {
            if (!i.unique() && List.of(i.fields()).equals(l.by)) {
                throw new IllegalArgumentException("index " + i.name() + " is not unique: use listBy");
            }
        }
        var page = new Listing<>(db, info, null, l, txn).limit(2).page();
        if (page.items().size() > 1) {
            throw new IllegalArgumentException("findBy is for a unique index; this one is not: use listBy");
        }
        return page.items().stream().findFirst();
    }
}
