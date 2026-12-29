// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import com.oliviadb.client.NativeClient;
import com.oliviadb.client.NativePool;
import com.oliviadb.client.NativeTransport;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.dsl.Db;
import com.oliviadb.spring.OliviaDbAutoConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Supplier;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.springframework.aop.support.StaticMethodMatcherPointcutAdvisor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.actuate.endpoint.SecurityContext;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.AnyNestedCondition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.health.actuate.endpoint.AdditionalHealthEndpointPath;
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroup;
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroups;
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroupsPostProcessor;
import org.springframework.boot.health.actuate.endpoint.HttpCodeStatusMapper;
import org.springframework.boot.health.actuate.endpoint.StatusAggregator;
import org.springframework.boot.health.autoconfigure.actuate.endpoint.HealthEndpointProperties;
import org.springframework.boot.health.autoconfigure.contributor.ConditionalOnEnabledHealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Role;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.util.StringUtils;

/**
 * Beans for {@code oliviadb.client.url} or {@code oliviadb.client.native-address}: the HTTP client
 * and/or the native connection, the {@code Db} ({@code oliviadb.client.db-class}, the generated
 * one), an {@link AggregateTemplate}, an {@link AggregateTransactionManager} for
 * {@code @Transactional}, the {@link
 * AsOf} advice, a health indicator (with spring-boot-health) and request metrics (with
 * Micrometer and a registry).
 */
@AutoConfiguration(
        after = OliviaDbAutoConfiguration.class,
        afterName = {
            "org.springframework.boot.testcontainers.service.connection.ServiceConnectionAutoConfiguration",
            "org.springframework.boot.micrometer.observation.autoconfigure.ObservationAutoConfiguration",
            "org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration",
            "org.springframework.boot.micrometer.metrics.autoconfigure.CompositeMeterRegistryAutoConfiguration",
            "org.springframework.boot.health.autoconfigure.actuate.endpoint.AvailabilityProbesAutoConfiguration"
        })
@ConditionalOnClass(Db.class)
@Conditional(OliviaDbClientAutoConfiguration.Configured.class)
@EnableConfigurationProperties(OliviaDbClientProperties.class)
public class OliviaDbClientAutoConfiguration {
    private static boolean configured(ConditionContext context, String name) {
        return StringUtils.hasText(context.getEnvironment().getProperty("oliviadb.client." + name));
    }

    /** The entries of {@code oliviadb.client.url}: a comma-separated string or a list. */
    private static List<String> urls(Environment environment) {
        return Binder.get(environment)
                .bind("oliviadb.client.url", Bindable.listOf(String.class))
                .orElse(List.of())
                .stream()
                .filter(StringUtils::hasText)
                .toList();
    }

    static class PropertiesConfigured implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return !urls(context.getEnvironment()).isEmpty() || configured(context, "native-address");
        }
    }

    static class HttpPropertyConfigured implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return !urls(context.getEnvironment()).isEmpty();
        }
    }

    static class NativePropertyConfigured implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return configured(context, "native-address");
        }
    }

    static class Configured extends AnyNestedCondition {
        Configured() {
            super(ConfigurationPhase.REGISTER_BEAN);
        }

        @Conditional(PropertiesConfigured.class)
        static class HasProperties {}

        @ConditionalOnBean(OliviaDbConnectionDetails.class)
        static class HasConnectionDetails {}
    }

    static class HttpConfigured extends AnyNestedCondition {
        HttpConfigured() {
            super(ConfigurationPhase.REGISTER_BEAN);
        }

        @Conditional(HttpPropertyConfigured.class)
        static class HasUrlProperty {}

        @ConditionalOnBean(OliviaDbConnectionDetails.class)
        static class HasConnectionDetails {}
    }

    static class NativeConfigured extends AnyNestedCondition {
        NativeConfigured() {
            super(ConfigurationPhase.REGISTER_BEAN);
        }

        @Conditional(NativePropertyConfigured.class)
        static class HasNativeProperty {}

        @ConditionalOnBean(OliviaDbConnectionDetails.class)
        static class HasConnectionDetails {}
    }

    private static OliviaDbConnectionDetails connectionDetails(
            OliviaDbClientProperties p, ObjectProvider<OliviaDbConnectionDetails> provider, Environment environment) {
        return provider.getIfAvailable(() -> new PropertiesOliviaDbConnectionDetails(p, environment));
    }

    private record PropertiesOliviaDbConnectionDetails(OliviaDbClientProperties p, Environment environment)
            implements OliviaDbConnectionDetails {
        @Override
        public String getUrl() {
            // A YAML list does not bind to the String property.
            List<String> nodes = p.getUrl() != null ? List.of() : urls(environment);
            return nodes.isEmpty() ? p.getUrl() : String.join(",", nodes);
        }

        @Override
        public String getNativeAddress() {
            return p.getNativeAddress();
        }

        @Override
        public String getApiKey() {
            return p.getApiKey();
        }

        @Override
        public String getToken() {
            return p.getToken();
        }

        @Override
        public Path getCaFile() {
            return p.getCaFile() == null ? null : Path.of(p.getCaFile());
        }

        @Override
        public String getServerName() {
            return p.getServerName();
        }
    }

    /**
     * The function the clients ask for their token, or null when they are given a fixed token or key: the
     * application's {@link OliviaDbTokenSupplier}, else the {@code getToken()} of its own connection details, asked
     * again whenever a new token is needed.
     */
    private static Supplier<String> tokens(OliviaDbConnectionDetails d, ObjectProvider<OliviaDbTokenSupplier> source) {
        OliviaDbTokenSupplier bean = source.getIfAvailable();
        if (bean != null) {
            return bean;
        }
        return d instanceof PropertiesOliviaDbConnectionDetails || !StringUtils.hasText(d.getToken())
                ? null
                : d::getToken;
    }

    /** Builds the configured HTTP {@link OliviaDbClient} bean when an HTTP URL is set. */
    @Bean
    @ConditionalOnMissingBean
    @Conditional(HttpConfigured.class)
    public OliviaDbClient oliviaDbClient(
            OliviaDbClientProperties p,
            ObjectProvider<OliviaDbConnectionDetails> details,
            ObjectProvider<OliviaDbClientCustomizer> customizers,
            ObjectProvider<OliviaDbTokenSupplier> tokenSupplier,
            Environment environment) {
        OliviaDbConnectionDetails d = connectionDetails(p, details, environment);
        if (!StringUtils.hasText(d.getUrl())) {
            return null;
        }
        OliviaDbClient.Builder b =
                OliviaDbClient.builder(Arrays.stream(StringUtils.tokenizeToStringArray(d.getUrl(), ","))
                        .map(URI::create)
                        .toList());
        if (p.getRetryFor() != null) {
            b.retryFor(p.getRetryFor());
        }
        if (p.getTimeout() != null) {
            b.timeout(p.getTimeout());
        }
        customizers.orderedStream().forEach(c -> c.customize(b));
        Supplier<String> tokens = tokens(d, tokenSupplier);
        if (tokens != null) {
            b.tokenSupplier(tokens);
        } else if (StringUtils.hasText(d.getToken())) {
            b.token(d.getToken());
        } else if (StringUtils.hasText(d.getApiKey())) {
            b.apiKey(d.getApiKey());
        }
        if (StringUtils.hasText(d.getServerName())) {
            b.serverName(d.getServerName());
            if (d.getCaFile() != null) {
                b.caFile(d.getCaFile());
            }
        } else if (d.getCaFile() != null) {
            b.sslContext(trusting(d.getCaFile()));
        }
        return b.build();
    }

    /** An SSLContext that trusts the certificates of a PEM file (and nothing else). */
    static SSLContext trusting(Path pem) {
        try (InputStream in = Files.newInputStream(pem)) {
            KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
            ks.load(null, null);
            int i = 0;
            for (Certificate c : CertificateFactory.getInstance("X.509").generateCertificates(in)) {
                ks.setCertificateEntry("ca" + i++, c);
            }
            if (i == 0) {
                throw new IllegalArgumentException("oliviadb.client.ca-file: no certificate in " + pem);
            }
            TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(ks);
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, tmf.getTrustManagers(), null);
            return ctx;
        } catch (IOException | GeneralSecurityException e) {
            throw new IllegalArgumentException("oliviadb.client.ca-file " + pem + ": " + e.getMessage(), e);
        }
    }

    /** Builds the auto-reconnecting {@link NativePool} bean when a native address is set. */
    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean(NativeTransport.class)
    @Conditional(NativeConfigured.class)
    public NativePool oliviaDbNativeClient(
            OliviaDbClientProperties p,
            ObjectProvider<OliviaDbConnectionDetails> details,
            ObjectProvider<OliviaDbClientCustomizer> customizers,
            ObjectProvider<OliviaDbTokenSupplier> tokenSupplier,
            Environment environment) {
        OliviaDbConnectionDetails d = connectionDetails(p, details, environment);
        String a = d.getNativeAddress();
        if (!StringUtils.hasText(a)) {
            return null;
        }
        validateNativeAddress(a);
        NativeClient.TlsOptions tls = new NativeClient.TlsOptions();
        if (d.getCaFile() != null) {
            tls.caFile(d.getCaFile());
        }
        if (StringUtils.hasText(d.getServerName())) {
            tls.serverName(d.getServerName());
        }
        Supplier<String> tokens = tokens(d, tokenSupplier);
        String scheme = tokens != null || StringUtils.hasText(d.getToken()) ? "bearer" : "token";
        NativePool pool = tokens != null
                ? NativePool.tls(List.of(a), tls, scheme, tokens, 1)
                : NativePool.tls(
                        List.of(a), tls, scheme, StringUtils.hasText(d.getToken()) ? d.getToken() : d.getApiKey(), 1);
        if (p.getRetryFor() != null) {
            // Three rounds over the nodes is the pool's default.
            pool.retry(p.getRetryFor(), 3);
        }
        if (p.getTimeout() != null) {
            pool.timeout(p.getTimeout());
        }
        customizers.orderedStream().forEach(c -> c.customize(pool));
        if (p.isConnectOnStart()) {
            try {
                pool.connect();
            } catch (RuntimeException e) {
                pool.close();
                throw e;
            }
        }
        return pool;
    }

    private static void validateNativeAddress(String a) {
        int colon = a.lastIndexOf(':');
        try {
            int port = Integer.parseInt(a.substring(colon + 1));
            if (colon > 0 && port >= 1 && port <= 65535) {
                return;
            }
        } catch (NumberFormatException e) {
            // Use the same configuration diagnostic for a missing or invalid port.
        }
        throw new IllegalArgumentException("oliviadb.client.native-address: expected host:port");
    }

    /**
     * Declares the {@code Db} bean as the class of {@code oliviadb.client.db-class}, not as {@code Db}:
     * Spring matches an injection point on the type the definition declares until the bean exists, so
     * a generated {@code BankNativeDb} could not be injected into a bean created before it
     * (OliviaDB/oliviadb#317).
     */
    @Bean
    static org.springframework.beans.factory.config.BeanFactoryPostProcessor oliviaDbBeanType(
            org.springframework.core.env.Environment env) {
        return beanFactory -> {
            String name = org.springframework.boot.context.properties.bind.Binder.get(env)
                    .bind("oliviadb.client.db-class", String.class)
                    .orElse(null);
            if (!StringUtils.hasText(name) || !beanFactory.containsBeanDefinition("oliviaDb")) {
                return;
            }
            if (beanFactory.getBeanDefinition("oliviaDb")
                    instanceof org.springframework.beans.factory.support.RootBeanDefinition root) {
                try {
                    root.setTargetType(org.springframework.util.ClassUtils.forName(
                            name, org.springframework.util.ClassUtils.getDefaultClassLoader()));
                } catch (ClassNotFoundException | LinkageError e) {
                    // The bean method reports it, with the property's name.
                }
            }
        };
    }

    /** The generated Db of {@code db-class} (or Db), on the native connection when there is one. */
    @Bean
    @ConditionalOnMissingBean(Db.class)
    public Db oliviaDb(
            OliviaDbClientProperties p, ObjectProvider<NativeTransport> nat, ObjectProvider<OliviaDbClient> http)
            throws ReflectiveOperationException {
        Class<?> c = p.getDbClass() == null
                ? Db.class
                : org.springframework.util.ClassUtils.forName(
                        p.getDbClass(), org.springframework.util.ClassUtils.getDefaultClassLoader());
        if (!Db.class.isAssignableFrom(c)) {
            throw new IllegalArgumentException("oliviadb.client.db-class: " + c.getName() + " is not a Db");
        }
        NativeTransport n = nat.getIfAvailable();
        if (n != null) {
            try {
                return (Db) c.getConstructor(NativeTransport.class).newInstance(n);
            } catch (NoSuchMethodException e) {
                if (n instanceof NativeClient) {
                    // Older generated classes still work with an application-supplied single connection.
                    return (Db) c.getConstructor(NativeClient.class).newInstance(n);
                }
                throw new NoSuchMethodException(c.getName()
                        + " needs a NativeTransport constructor for the reconnecting pool; regenerate the Db class");
            }
        }
        return (Db) c.getConstructor(OliviaDbClient.class).newInstance(http.getObject());
    }

    /**
     * Compares the schema the {@code Db} class was generated from with the server's, once the
     * context is ready ({@code oliviadb.client.schema-check}): the catalog with {@code url}, the
     * registry's layouts with only {@code native-address}. With the default {@code warn} a server
     * that does not answer is logged and the start goes on (lazy start); {@code fail} refuses to
     * start when the check cannot run too.
     */
    @Bean
    @ConditionalOnMissingBean(name = "oliviaDbSchemaCheck")
    public org.springframework.beans.factory.SmartInitializingSingleton oliviaDbSchemaCheck(
            OliviaDbClientProperties p,
            Db db,
            ObjectProvider<OliviaDbClient> http,
            ObjectProvider<NativeTransport> nat) {
        SchemaCheck.Mode mode = SchemaCheck.Mode.of(p.getSchemaCheck());
        return () -> SchemaCheck.run(
                mode,
                db.getClass(),
                http.getIfAvailable(),
                nat.getIfAvailable(),
                org.apache.commons.logging.LogFactory.getLog(SchemaCheck.class));
    }

    /** Translates the server's refusals into Spring's data access exceptions for {@code @Repository} beans. */
    @Bean
    @ConditionalOnMissingBean
    public AggregateExceptionTranslator aggregateExceptionTranslator() {
        return new AggregateExceptionTranslator();
    }

    /** Creates the {@link AggregateTemplate} bean backed by {@code db}. */
    @Bean
    @ConditionalOnMissingBean
    public AggregateTemplate<Db> aggregateTemplate(Db db) {
        return new AggregateTemplate<>(db);
    }

    /**
     * Always registered: with another transaction manager in the context (the DL/I one) the
     * application names this one ({@code @Transactional("aggregateTransactionManager")}), and a
     * template write inside the other's transaction is refused rather than sent on its own.
     */
    @Bean
    @ConditionalOnMissingBean(AggregateTransactionManager.class)
    public AggregateTransactionManager aggregateTransactionManager(Db db) {
        return new AggregateTransactionManager(db);
    }

    /** Which manager an unqualified {@code @Transactional} gets with the DL/I one present: see {@link PrimaryTransactionManager}. */
    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    static PrimaryTransactionManager oliviaDbPrimaryTransactionManager() {
        return new PrimaryTransactionManager();
    }

    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    static StaticMethodMatcherPointcutAdvisor oliviaDbAsOfAdvisor() {
        return AsOfInterceptor.advisor();
    }

    /**
     * Off with {@code management.health.oliviadb-client.enabled=false} or {@code
     * management.health.defaults.enabled=false} (Spring Boot reference, Actuator, Endpoints,
     * "Disabling Auto-configured Health Indicators").
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.boot.health.contributor.HealthIndicator")
    static class Health {
        @Bean
        @ConditionalOnMissingBean(name = "oliviaDbClientHealthIndicator")
        @ConditionalOnEnabledHealthIndicator("oliviadb-client")
        OliviaDbClientHealthIndicator oliviaDbClientHealthIndicator(
                ObjectProvider<OliviaDbClient> http, ObjectProvider<NativeTransport> nat) {
            return new OliviaDbClientHealthIndicator(http.getIfAvailable(), nat.getIfAvailable());
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(
            name = {
                "org.springframework.boot.actuate.endpoint.SecurityContext",
                "org.springframework.boot.health.actuate.endpoint.HealthEndpointGroupsPostProcessor"
            })
    @ConditionalOnEnabledHealthIndicator("oliviadb-client")
    static class Readiness {
        @Bean
        HealthEndpointGroupsPostProcessor oliviaDbReadiness(ObjectProvider<HealthEndpointProperties> properties) {
            // A test slice (@DataOliviaDbTest) loads this configuration without the actuator's own
            // (OliviaDB/oliviadb#573): no properties bean then, no settings of the readiness group.
            HealthEndpointProperties health = properties.getIfAvailable();
            return groups -> {
                HealthEndpointGroup readiness = groups.get("readiness");
                HealthEndpointProperties.Group settings =
                        health == null ? null : health.getGroup().get("readiness");
                if (readiness == null
                        || (settings != null && (settings.getInclude() != null || settings.getExclude() != null))) {
                    return groups;
                }
                var named = new LinkedHashMap<String, HealthEndpointGroup>();
                groups.getNames().forEach(name -> named.put(name, groups.get(name)));
                named.put("readiness", new OliviaDbReadinessGroup(readiness));
                return HealthEndpointGroups.of(groups.getPrimary(), named);
            };
        }

        private record OliviaDbReadinessGroup(HealthEndpointGroup delegate) implements HealthEndpointGroup {
            @Override
            public boolean isMember(String name) {
                return "oliviaDbClient".equals(name) || delegate.isMember(name);
            }

            @Override
            public boolean showComponents(SecurityContext security) {
                return delegate.showComponents(security);
            }

            @Override
            public boolean showDetails(SecurityContext security) {
                return delegate.showDetails(security);
            }

            @Override
            public StatusAggregator getStatusAggregator() {
                return delegate.getStatusAggregator();
            }

            @Override
            public HttpCodeStatusMapper getHttpCodeStatusMapper() {
                return delegate.getHttpCodeStatusMapper();
            }

            @Override
            public AdditionalHealthEndpointPath getAdditionalPath() {
                return delegate.getAdditionalPath();
            }
        }
    }

    /** The requests as observations, with Micrometer's observation API and a registry. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(io.micrometer.observation.ObservationRegistry.class)
    static class Observations {
        @Bean
        @ConditionalOnBean(io.micrometer.observation.ObservationRegistry.class)
        OliviaDbObservations oliviaDbObservations(io.micrometer.observation.ObservationRegistry reg, Db db) {
            OliviaDbObservations o = new OliviaDbObservations(reg);
            db.instrument(o);
            return o;
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(MeterRegistry.class)
    static class Metrics {
        @Bean
        @ConditionalOnBean(MeterRegistry.class)
        OliviaDbClientMetrics oliviaDbClientMetrics(MeterRegistry reg, Db db) {
            OliviaDbClientMetrics m = new OliviaDbClientMetrics(reg);
            db.observe(m);
            return m;
        }

        @Bean
        @ConditionalOnBean(MeterRegistry.class)
        OliviaDbRetryMetrics oliviaDbRetryMetrics(MeterRegistry reg) {
            return new OliviaDbRetryMetrics(reg);
        }
    }
}
