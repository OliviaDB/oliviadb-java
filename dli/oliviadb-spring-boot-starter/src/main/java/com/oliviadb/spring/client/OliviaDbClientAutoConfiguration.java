// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import com.oliviadb.client.NativeClient;
import com.oliviadb.client.OliviaDbClient;
import com.oliviadb.client.dsl.Db;
import com.oliviadb.spring.OliviaDbAutoConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.springframework.aop.support.StaticMethodMatcherPointcutAdvisor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.health.autoconfigure.contributor.ConditionalOnEnabledHealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Role;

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
            "org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration",
            "org.springframework.boot.micrometer.metrics.autoconfigure.CompositeMeterRegistryAutoConfiguration"
        })
@ConditionalOnClass(Db.class)
@ConditionalOnExpression("'${oliviadb.client.url:}' != '' or '${oliviadb.client.native-address:}' != ''")
@EnableConfigurationProperties(OliviaDbClientProperties.class)
public class OliviaDbClientAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "oliviadb.client", name = "url")
    public OliviaDbClient oliviaDbClient(OliviaDbClientProperties p) {
        OliviaDbClient.Builder b = OliviaDbClient.builder(URI.create(p.getUrl()));
        if (p.getToken() != null) {
            b.token(p.getToken());
        } else if (p.getApiKey() != null) {
            b.apiKey(p.getApiKey());
        }
        if (p.getCaFile() != null) {
            b.sslContext(trusting(Path.of(p.getCaFile())));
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

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "oliviadb.client", name = "native-address")
    public NativeClient oliviaDbNativeClient(OliviaDbClientProperties p) {
        String a = p.getNativeAddress();
        int colon = a.lastIndexOf(':');
        if (colon <= 0) {
            throw new IllegalArgumentException("oliviadb.client.native-address: host:port, not " + a);
        }
        NativeClient.TlsOptions tls = new NativeClient.TlsOptions();
        if (p.getCaFile() != null) {
            tls.caFile(Path.of(p.getCaFile()));
        }
        if (p.getServerName() != null) {
            tls.serverName(p.getServerName());
        }
        String scheme = p.getToken() != null ? "bearer" : "token";
        String credential = p.getToken() != null ? p.getToken() : p.getApiKey();
        return NativeClient.connectTls(
                a.substring(0, colon), Integer.parseInt(a.substring(colon + 1)), tls, scheme, credential);
    }

    /** The generated Db of {@code db-class} (or Db), on the native connection when there is one. */
    @Bean
    @ConditionalOnMissingBean(Db.class)
    public Db oliviaDb(
            OliviaDbClientProperties p, ObjectProvider<NativeClient> nat, ObjectProvider<OliviaDbClient> http)
            throws ReflectiveOperationException {
        Class<?> c = p.getDbClass() == null ? Db.class : Class.forName(p.getDbClass());
        if (!Db.class.isAssignableFrom(c)) {
            throw new IllegalArgumentException("oliviadb.client.db-class: " + c.getName() + " is not a Db");
        }
        NativeClient n = nat.getIfAvailable();
        if (n != null) {
            // The generated class takes the native transport (NativeDb) or the client (Db).
            for (Constructor<?> k : c.getConstructors()) {
                if (k.getParameterCount() == 1 && k.getParameterTypes()[0].isAssignableFrom(NativeClient.class)) {
                    return (Db) k.newInstance(n);
                }
            }
            throw new NoSuchMethodException(c.getName() + " has no constructor for a native connection");
        }
        Constructor<?> k = c.getConstructor(OliviaDbClient.class);
        return (Db) k.newInstance(http.getObject());
    }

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
                ObjectProvider<OliviaDbClient> http, ObjectProvider<NativeClient> nat) {
            return new OliviaDbClientHealthIndicator(http.getIfAvailable(), nat.getIfAvailable());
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
    }
}
