// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.repository;

import com.oliviadb.dli.DliStatus;
import com.oliviadb.dli.Pcb;
import com.oliviadb.dli.SsaList;
import com.oliviadb.dli.mapping.SegmentMapper;
import com.oliviadb.spring.DliTemplate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** The implementation behind every {@link DliCrudRepository}. */
public class SimpleDliRepository<T extends Record, K> implements DliCrudRepository<T, K> {
    private final DliTemplate t;
    private final String psb;
    private final int pcb;
    private final SegmentMapper<T> m;

    /** Creates a repository executing DL/I CRUD calls for segment record {@code type} on {@code psb} PCB {@code pcb}. */
    public SimpleDliRepository(DliTemplate t, String psb, int pcb, Class<T> type) {
        this.t = t;
        this.psb = psb;
        this.pcb = pcb;
        this.m = SegmentMapper.of(type, t.runtime());
    }

    private <X extends Record> SegmentMapper<X> mapper(Class<X> c) {
        return SegmentMapper.of(c, t.runtime());
    }

    /** SSAs for the path of `type`'s ancestors, qualified on their keys (root first). */
    private SsaList path(Class<?> type, List<?> keys) {
        List<Class<?>> chain = new ArrayList<>();
        for (Class<?> c = mapper(asRecord(type)).parentType();
                c != null;
                c = mapper(asRecord(c)).parentType()) {
            chain.add(0, c);
        }
        if (chain.size() != keys.size()) {
            throw new IllegalArgumentException(
                    type.getSimpleName() + " has " + chain.size() + " ancestors, " + keys.size() + " keys given");
        }
        if (chain.isEmpty()) {
            throw new IllegalArgumentException(type.getSimpleName() + " is a root: it has no parents");
        }
        SsaList s = null;
        for (int i = 0; i < chain.size(); i++) {
            SegmentMapper<?> pm = mapper(asRecord(chain.get(i)));
            s = s == null ? SsaList.of(pm.segment()) : s.ssa(pm.segment());
            s.qualify(pm.keyField(), SsaList.Op.EQ, pm.keyBytes(keys.get(i)));
        }
        return s;
    }

    @SuppressWarnings("unchecked")
    private static Class<? extends Record> asRecord(Class<?> c) {
        return (Class<? extends Record>) c;
    }

    private void rootOnly(String what) {
        if (m.parentType() != null) {
            throw new UnsupportedOperationException(
                    what + " is for roots; " + m.segment() + " is a dependent: use findChildren/insertChild");
        }
    }

    private SsaList byKey(K key) {
        return SsaList.of(m.segment()).qualify(m.keyField(), SsaList.Op.EQ, m.keyBytes(key));
    }

    private static boolean notFound(DliStatus s) {
        return "GE".equals(s.code()) || "GB".equals(s.code());
    }

    private static void check(DliStatus s, String what) {
        if (!s.ok()) {
            throw com.oliviadb.dli.DliException.of(s, what);
        }
    }

    @Override
    public Optional<T> findById(K key) {
        rootOnly("findById");
        return t.execute(psb, p -> {
            Pcb c = p.pcb(pcb);
            byte[] io = new byte[c.ioSize()];
            DliStatus st = c.call("GU", io, byKey(key).bytes(t.runtime()));
            if (notFound(st)) {
                return Optional.empty();
            }
            check(st, "GU " + m.segment());
            return Optional.of(m.read(io));
        });
    }

    @Override
    public boolean existsById(K key) {
        return findById(key).isPresent();
    }

    private List<T> scan() {
        return t.execute(psb, p -> {
            Pcb c = p.pcb(pcb);
            List<T> out = new ArrayList<>();
            String f = "GU";
            while (true) {
                byte[] io = new byte[c.ioSize()];
                DliStatus st = c.call(f, io, SsaList.of(m.segment()).bytes(t.runtime()));
                if (notFound(st)) {
                    return out;
                }
                check(st, f + " " + m.segment());
                out.add(m.read(io));
                f = "GN";
            }
        });
    }

    @Override
    public List<T> findAll() {
        return scan();
    }

    @Override
    public long count() {
        return scan().size();
    }

    @Override
    public T save(T r) {
        rootOnly("save");
        @SuppressWarnings("unchecked")
        K key = (K) m.keyOf(r);
        return t.execute(psb, p -> {
            Pcb c = p.pcb(pcb);
            byte[] io = new byte[c.ioSize()];
            DliStatus st = c.call("GHU", io, byKey(key).bytes(t.runtime()));
            if (st.ok()) {
                m.replace(c, r, java.util.Arrays.copyOf(io, m.length()));
            } else if (notFound(st)) {
                m.insert(c, r, null);
            } else {
                check(st, "GHU " + m.segment());
            }
            return r;
        });
    }

    @Override
    public void deleteById(K key) {
        rootOnly("deleteById");
        t.execute(psb, p -> {
            Pcb c = p.pcb(pcb);
            byte[] io = new byte[c.ioSize()];
            DliStatus st = c.call("GHU", io, byKey(key).bytes(t.runtime()));
            if (notFound(st)) {
                return null;
            }
            check(st, "GHU " + m.segment());
            check(c.call("DLET", io), "DLET " + m.segment());
            return null;
        });
    }

    @Override
    public <C extends Record> List<C> findChildren(List<?> parentKeys, Class<C> type) {
        SegmentMapper<C> cm = mapper(type);
        SsaList parents = path(type, parentKeys);
        return t.execute(psb, p -> {
            Pcb c = p.pcb(pcb);
            List<C> out = new ArrayList<>();
            byte[] io = new byte[c.ioSize()];
            DliStatus st = c.call("GU", io, parents.bytes(t.runtime()));
            if (notFound(st)) {
                return out;
            }
            check(st, "GU parent of " + cm.segment());
            while (true) {
                io = new byte[c.ioSize()];
                st = c.call("GNP", io, SsaList.of(cm.segment()).bytes(t.runtime()));
                if (notFound(st)) {
                    return out;
                }
                check(st, "GNP " + cm.segment());
                out.add(cm.read(io));
            }
        });
    }

    @Override
    public <C extends Record> C insertChild(List<?> parentKeys, C child) {
        @SuppressWarnings("unchecked")
        Class<C> type = (Class<C>) child.getClass();
        SegmentMapper<C> cm = mapper(type);
        SsaList parents = path(type, parentKeys);
        return t.execute(psb, p -> {
            cm.insert(p.pcb(pcb), child, parents);
            return child;
        });
    }
}
