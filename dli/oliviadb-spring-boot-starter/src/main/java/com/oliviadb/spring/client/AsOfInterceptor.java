// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.springframework.aop.support.AopUtils;
import org.springframework.aop.support.StaticMethodMatcherPointcutAdvisor;

/**
 * Binds the version of an {@link AsOf} parameter to the thread for the call. Advises the methods
 * of Spring beans that have such a parameter.
 */
public final class AsOfInterceptor implements MethodInterceptor {
    private static final ThreadLocal<Long> VERSION = new ThreadLocal<>();

    /** The version the thread reads at ({@link AsOf}), or null for the current data. */
    public static Long version() {
        return VERSION.get();
    }

    static int parameter(Method m) {
        Annotation[][] all = m.getParameterAnnotations();
        for (int i = 0; i < all.length; i++) {
            for (Annotation a : all[i]) {
                if (a instanceof AsOf) {
                    Class<?> t = m.getParameterTypes()[i];
                    if (t != long.class && t != Long.class) {
                        throw new IllegalStateException(
                                "@AsOf on " + m + ": parameter " + i + " is " + t.getName() + ", not long or Long");
                    }
                    return i;
                }
            }
        }
        return -1;
    }

    @Override
    public Object invoke(MethodInvocation inv) throws Throwable {
        Method m = inv.getThis() == null
                ? inv.getMethod()
                : AopUtils.getMostSpecificMethod(inv.getMethod(), inv.getThis().getClass());
        int i = parameter(m);
        if (i < 0) {
            return inv.proceed();
        }
        Long before = VERSION.get();
        Object v = inv.getArguments()[i];
        if (v != null && (Long) v < 0) {
            // A version is unsigned on the wire: a negative one would be sent as a huge number.
            throw new IllegalArgumentException("@AsOf on " + m + ": the version is " + v
                    + "; versions are 0 or more (null reads the current data)");
        }
        if (v == null) {
            VERSION.remove();
        } else {
            VERSION.set((Long) v);
        }
        try {
            return inv.proceed();
        } finally {
            if (before == null) {
                VERSION.remove();
            } else {
                VERSION.set(before);
            }
        }
    }

    /** The advisor: methods with an {@link AsOf} parameter. */
    public static StaticMethodMatcherPointcutAdvisor advisor() {
        return new StaticMethodMatcherPointcutAdvisor(new AsOfInterceptor()) {
            @Override
            public boolean matches(Method method, Class<?> targetClass) {
                return parameter(AopUtils.getMostSpecificMethod(method, targetClass)) >= 0;
            }
        };
    }
}
