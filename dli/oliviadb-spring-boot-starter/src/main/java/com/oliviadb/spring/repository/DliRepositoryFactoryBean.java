// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.repository;

import com.oliviadb.spring.DliTemplate;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ResolvableType;

/**
 * A repository interface's implementation: its {@link DliCrudRepository} methods by
 * {@link SimpleDliRepository}, its default methods as written. Any other abstract method
 * is refused when the bean is created (no query derivation yet).
 */
public class DliRepositoryFactoryBean<R> implements FactoryBean<R> {
    private final Class<R> iface;

    @Autowired
    private DliTemplate template;

    /** Creates a Spring {@code FactoryBean} producing a dynamic proxy for DL/I repository interface {@code iface}. */
    public DliRepositoryFactoryBean(Class<R> iface) {
        this.iface = iface;
    }

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public R getObject() {
        DliRepository ann = iface.getAnnotation(DliRepository.class);
        ResolvableType rt = ResolvableType.forClass(iface).as(DliCrudRepository.class);
        Class<?> type = rt.getGeneric(0).resolve();
        if (type == null || !Record.class.isAssignableFrom(type)) {
            throw new IllegalStateException(iface.getName() + ": the segment type must be a record");
        }
        for (Method m : iface.getMethods()) {
            if (!m.isDefault()
                    && m.getDeclaringClass() != DliCrudRepository.class
                    && m.getDeclaringClass() != Object.class) {
                throw new IllegalStateException(iface.getName() + "." + m.getName()
                        + ": not a DliCrudRepository method; write it as a default method using them");
            }
        }
        SimpleDliRepository impl = new SimpleDliRepository(template, ann.psb(), ann.pcb(), (Class) type);
        return (R) Proxy.newProxyInstance(iface.getClassLoader(), new Class<?>[] {iface}, (proxy, m, args) -> {
            if (m.getDeclaringClass() == Object.class) {
                return switch (m.getName()) {
                    case "toString" -> iface.getSimpleName() + "(" + ann.psb() + ")";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(m.getName());
                };
            }
            if (m.isDefault()) {
                return MethodHandles.privateLookupIn(iface, MethodHandles.lookup())
                        .unreflectSpecial(m, iface)
                        .bindTo(proxy)
                        .invokeWithArguments(args == null ? new Object[0] : args);
            }
            try {
                return SimpleDliRepository.class
                        .getMethod(m.getName(), m.getParameterTypes())
                        .invoke(impl, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        });
    }

    @Override
    public Class<?> getObjectType() {
        return iface;
    }
}
