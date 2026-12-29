// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.repository.query;

import com.oliviadb.data.AsOf;
import com.oliviadb.data.Scan;
import java.lang.reflect.Method;
import java.util.List;
import org.springframework.core.MethodParameter;
import org.springframework.data.core.TypeInformation;
import org.springframework.data.projection.ProjectionFactory;
import org.springframework.data.repository.core.RepositoryMetadata;
import org.springframework.data.repository.query.Parameter;
import org.springframework.data.repository.query.Parameters;
import org.springframework.data.repository.query.ParametersSource;
import org.springframework.data.repository.query.QueryMethod;

/** A repository query method: {@code @Scan} on the method, {@code @AsOf} on a parameter (not bound to the query). */
public class OliviaDbQueryMethod extends QueryMethod {
    private final Method method;

    /** Creates query method metadata inspecting {@code @Scan} and {@code @AsOf} annotations. */
    public OliviaDbQueryMethod(Method method, RepositoryMetadata metadata, ProjectionFactory factory) {
        super(method, metadata, factory, OliviaDbParameters::new);
        this.method = method;
    }

    /** Returns the underlying Java repository {@link Method}. */
    public Method getMethod() {
        return method;
    }

    /** Returns {@code true} if this query method is explicitly annotated with {@code @Scan}. */
    public boolean isScan() {
        return method.isAnnotationPresent(Scan.class);
    }

    /** The {@code @AsOf} parameter's index, or -1. */
    public int asOfIndex() {
        for (Parameter p : getParameters()) {
            if (((OliviaDbParameter) p).isAsOf()) {
                return p.getIndex();
            }
        }
        return -1;
    }

    /** Parameters where {@code @AsOf} is special (not a query value). */
    public static class OliviaDbParameters extends Parameters<OliviaDbParameters, OliviaDbParameter> {
        /** Creates parameter metadata from Spring Data's {@link ParametersSource}. */
        public OliviaDbParameters(ParametersSource source) {
            super(source, mp -> new OliviaDbParameter(mp, source.getDomainTypeInformation()));
        }

        private OliviaDbParameters(List<OliviaDbParameter> ps) {
            super(ps);
        }

        @Override
        protected OliviaDbParameters createFrom(List<OliviaDbParameter> ps) {
            return new OliviaDbParameters(ps);
        }
    }

    /** Specializes Spring Data {@link Parameter} to recognize {@code @AsOf} point-in-time parameters. */
    public static class OliviaDbParameter extends Parameter {
        private final boolean asOf;

        OliviaDbParameter(MethodParameter mp, TypeInformation<?> domain) {
            super(mp, domain);
            this.asOf = mp.hasParameterAnnotation(AsOf.class);
            if (asOf && mp.getParameterType() != long.class && mp.getParameterType() != Long.class) {
                throw new IllegalStateException(
                        mp.getMethod() + ": an @AsOf parameter is a long (an OliviaDB commit version)");
            }
        }

        /** Returns {@code true} if this parameter is annotated with {@code @AsOf}. */
        public boolean isAsOf() {
            return asOf;
        }

        @Override
        public boolean isSpecialParameter() {
            return asOf || super.isSpecialParameter();
        }
    }
}
