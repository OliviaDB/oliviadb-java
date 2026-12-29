// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.testcontainers;

import com.oliviadb.client.NativeClient;
import com.oliviadb.client.OliviaDbClient;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.DockerImageName;

/**
 * An OliviaDB server in a container for tests: the image's {@code oliviadb-server} with a schema, API keys
 * for the principals the test names, a certificate made at the first start (served over TLS, trusted by the
 * clients this class returns), the HTTP port and the native protocol's port.
 *
 * {@snippet :
 * import com.oliviadb.client.NativeClient;
 * import com.oliviadb.client.OliviaDbClient;
 * import com.oliviadb.testcontainers.OliviaDbContainer;
 * import java.nio.file.Path;
 * import java.util.Map;
 * try (OliviaDbContainer db = new OliviaDbContainer("ghcr.io/oliviadb/oliviadb:0.7.1")
 *         .withSchema(Path.of("src/main/resources/ledger.olv"))
 *         .withKey("teller", Map.of())
 *         .withKey("support", Map.of("branch", "B1"))) {
 *     db.start();
 *     try (NativeClient c = db.connect("teller"); OliviaDbClient h = db.http("teller")) {
 *         h.request("GET", "/v1/health", null);
 *     }
 * }
 * }
 *
 * The keys are random per container and are read with {@link #key(String)}. The ports stay the same across
 * {@link #restartWith(Path)}, which stops the server, replaces the schema and starts it again on the same data
 * directory: the test for a schema's evolution. {@link #cli(String...)} runs the {@code oliviadb} command in
 * the container (for example {@code cli("schema", "plan", "/data/schema.olv", "--against", "/data/store")}).
 *
 * <p>The server's data directory is the container's {@code /data/store}: it is removed with the container.
 * A fresh tenant for a test is a fresh container, or a key of another tenant ({@link #withKey(String, String,
 * Map, List)}); a tenant's data are invisible to the others.
 */
public class OliviaDbContainer extends GenericContainer<OliviaDbContainer> {
    /** The HTTP port inside the container. */
    public static final int HTTP_PORT = 8443;
    /** The native protocol's port inside the container. */
    public static final int NATIVE_PORT = 7655;

    private static final String START = "set -e; umask 077; if [ ! -s /data/tls/server.pem ]; then mkdir -p /data/tls; "
            + "openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -days 30 -subj /CN=localhost "
            + "-addext 'subjectAltName=DNS:localhost,IP:127.0.0.1' -addext 'basicConstraints=critical,CA:FALSE' "
            + "-keyout /data/tls/server.key -out /data/tls/server.pem 2>/dev/null; fi; "
            + "exec oliviadb-server --config /data/config.json";

    private record Key(
            String tenant, String principal, Map<String, String> attrs, List<String> scopes, String secret) {}

    private final List<Key> keys = new ArrayList<>();
    private final Set<String> jwtAttrClaims = new LinkedHashSet<>();
    private final TestJwtIssuer jwtIssuer = new TestJwtIssuer();
    private final AtomicLong freshTenantSeq = new AtomicLong();
    private String connectionPrincipal;
    private TenantSession connectionTenant;
    private String tenant = "test";
    private String defaultPrincipal;
    private boolean ephemeral;
    private final List<Path> schemas = new ArrayList<>();
    private String schemaText;
    private int httpPort;
    private int nativePort;
    private String containerName;
    private Path caFile;

    /** A container of this image, for example {@code ghcr.io/oliviadb/oliviadb:0.7.1}. */
    public OliviaDbContainer(String image) {
        this(DockerImageName.parse(image));
    }

    /** Creates a container running the specified parsed Docker image. */
    public OliviaDbContainer(DockerImageName image) {
        super(image);
        this.httpPort = freePort(20000, 30000, 0);
        this.nativePort = freePort(20000, 30000, httpPort);
        bindPorts();
        withCreateContainerCmdModifier(cmd -> {
            if (containerName != null) {
                cmd.withName(containerName);
            }
            cmd.withEntrypoint("/usr/bin/tini", "--", "sh", "-c", START);
            cmd.withCmd(new String[0]);
            // The image's health check probes the SQL projection's port, which this server does not serve.
            cmd.withHealthcheck(new com.github.dockerjava.api.model.HealthCheck().withTest(List.of("NONE")));
        });
        // Ready when GET /readyz answers 200, asked from the host on the mapped port: the core image holds no
        // curl (its own health check is `oliviadb-server --health`), so nothing is run inside the container.
        // The certificate is made at the first start and fetched after it, so it is not checked here; the
        // clients this class returns do trust it.
        waitingFor(org.testcontainers.containers.wait.strategy.Wait.forHttp("/readyz")
                .forPort(HTTP_PORT)
                .usingTls()
                .allowInsecure()
                .forStatusCode(200)
                .withStartupTimeout(java.time.Duration.ofSeconds(120)));
    }

    private void bindPorts() {
        // Exposed as well as bound: the HTTP wait strategy asks for the mapping of an exposed port and
        // logs a warning (and waits anyway) for one that is only bound.
        if (!getExposedPorts().contains(HTTP_PORT)) {
            addExposedPorts(HTTP_PORT, NATIVE_PORT);
        }
        setPortBindings(
                List.of("127.0.0.1:" + httpPort + ":" + HTTP_PORT, "127.0.0.1:" + nativePort + ":" + NATIVE_PORT));
    }

    private void beforeStart(String what) {
        if (getContainerId() != null) {
            throw new IllegalStateException(what + " is given before the container starts");
        }
    }

    /**
     * Publishes the HTTP and the native port on these host ports (on 127.0.0.1) instead of free ports picked at
     * random from 20000-29999, for a CI that assigns a container its ports. Call it before the container starts;
     * a port that is taken makes the start fail, as Docker reports it.
     */
    public OliviaDbContainer withPorts(int http, int nativePort) {
        beforeStart("withPorts");
        checkPort(http);
        checkPort(nativePort);
        if (http == nativePort) {
            throw new IllegalArgumentException("the HTTP and the native port must differ: " + http);
        }
        this.httpPort = http;
        this.nativePort = nativePort;
        bindPorts();
        return this;
    }

    /**
     * Picks the two host ports at random from {@code [from, to)} (free on 127.0.0.1 and ::1 when picked) instead
     * of 20000-29999, for a CI that assigns a range of ports. Call it before the container starts.
     */
    public OliviaDbContainer withPortRange(int from, int to) {
        beforeStart("withPortRange");
        checkPort(from);
        checkPort(to - 1);
        if (to - from < 2) {
            throw new IllegalArgumentException("a range of two ports at least is needed: [" + from + ", " + to + ")");
        }
        this.httpPort = freePort(from, to, 0);
        this.nativePort = freePort(from, to, httpPort);
        bindPorts();
        return this;
    }

    /**
     * Gives the Docker container this name ({@code docker create --name}), for a CI that tells its containers by
     * name. Call it before the container starts; a name that is in use makes the start fail, as Docker reports it.
     */
    public OliviaDbContainer withName(String name) {
        beforeStart("withName");
        if (name == null || !name.matches("[a-zA-Z0-9][a-zA-Z0-9_.-]*")) {
            throw new IllegalArgumentException(
                    "a container name is letters, digits, _ . - and starts with a letter or digit: " + name);
        }
        this.containerName = name;
        return this;
    }

    private static void checkPort(int port) {
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("not a port: " + port);
        }
    }

    /**
     * Adds a schema ({@code .olv} file) the server enforces; call several times or pass several paths to
     * combine files in order (for example a schema and a test profile). Its profiles are the keys' principals'
     * access.
     */
    public OliviaDbContainer withSchema(Path olv) {
        schemas.add(Objects.requireNonNull(olv));
        this.schemaText = readSchemas(schemas);
        return this;
    }

    /**
     * Adds several schema ({@code .olv}) files the server enforces, joined in the given order (for example a
     * schema and a test profile).
     */
    public OliviaDbContainer withSchema(Path first, Path... more) {
        withSchema(first);
        for (Path p : Objects.requireNonNull(more)) {
            withSchema(p);
        }
        return this;
    }

    String schemaText() {
        return schemaText;
    }

    private static String readSchemas(List<Path> paths) {
        if (paths.isEmpty()) {
            return null;
        }
        return String.join("\n", paths.stream().map(OliviaDbContainer::read).toList());
    }

    /** The tenant of the keys added from now on without a tenant of their own (default {@code test}). */
    public OliviaDbContainer withTenant(String tenant) {
        this.tenant = Objects.requireNonNull(tenant);
        return this;
    }

    /**
     * The principal whose API key Spring Boot's {@code @ServiceConnection} uses by default.
     * When unset, the first key registered with {@link #withKey} is used.
     */
    public OliviaDbContainer withDefaultPrincipal(String principal) {
        this.defaultPrincipal = Objects.requireNonNull(principal);
        return this;
    }

    /**
     * Declare extra user-attribute claim names that the built-in test JWT issuer forwards to
     * server row predicates for {@link #freshTenant} sessions (attributes given to {@link #withKey}
     * are registered automatically).
     */
    public OliviaDbContainer withJwtAttrClaims(String... attrNames) {
        for (String name : attrNames) {
            jwtAttrClaims.add(Objects.requireNonNull(name));
        }
        return this;
    }

    /**
     * Adds a key (random, kept by this container) for a principal, with scopes {@code read} and {@code write}.
     * Calling this more than once for the same principal registers several distinct keys (for example with
     * different attributes or scopes).
     */
    public OliviaDbContainer withKey(String principal, Map<String, String> attrs) {
        return withKey(tenant, principal, attrs, List.of("read", "write"));
    }

    /**
     * Adds a key for a principal of a tenant, with key scopes ({@code read}, {@code write}, {@code admin}; the
     * configuration member {@code scopes} of 0.6). Calling this more than once for the same tenant and
     * principal registers several distinct keys.
     */
    public OliviaDbContainer withKey(String tenant, String principal, Map<String, String> attrs, List<String> scopes) {
        Objects.requireNonNull(tenant);
        Objects.requireNonNull(principal);
        byte[] b = new byte[18];
        new SecureRandom().nextBytes(b);
        keys.add(new Key(
                tenant,
                principal,
                Map.copyOf(attrs),
                List.copyOf(scopes),
                "olv-test-" + HexFormat.of().formatHex(b)));
        jwtAttrClaims.addAll(attrs.keySet());
        return this;
    }

    /**
     * Runs the server in its ephemeral mode for faster tests: the store is a temporary directory inside the
     * container that is not synced to disk and is thrown away when the server ends. The server must be 0.6.0 or
     * newer (older ones ignore the setting and the start fails with a message). Data does not survive a restart, so
     * {@link #restartWith(Path)} is refused; use a normal container for tests of a schema's evolution.
     * Call it before the container starts.
     */
    public OliviaDbContainer ephemeral() {
        if (getContainerId() != null) {
            throw new IllegalStateException("ephemeral() is given before the container starts");
        }
        this.ephemeral = true;
        return this;
    }

    /** Whether {@link #ephemeral()} was asked for. */
    public boolean isEphemeral() {
        return ephemeral;
    }

    @Override
    protected void configure() {
        if (keys.isEmpty()) {
            throw new IllegalStateException("OliviaDbContainer: give at least one key with withKey");
        }
        if (defaultPrincipal != null) {
            key(defaultPrincipal); // fail fast if the named default principal has no key
        }
        if (schemaText != null) {
            withCopyToContainer(Transferable.of(schemaText.getBytes(StandardCharsets.UTF_8), 0644), "/data/schema.olv");
        }
        withCopyToContainer(
                Transferable.of(jwtIssuer.jwksJson().getBytes(StandardCharsets.UTF_8), 0644), "/data/jwks.json");
        withCopyToContainer(Transferable.of(config().getBytes(StandardCharsets.UTF_8), 0644), "/data/config.json");
    }

    private void rewriteFiles() {
        if (schemaText != null) {
            copyFileToContainer(Transferable.of(schemaText.getBytes(StandardCharsets.UTF_8), 0644), "/data/schema.olv");
        }
        copyFileToContainer(
                Transferable.of(jwtIssuer.jwksJson().getBytes(StandardCharsets.UTF_8), 0644), "/data/jwks.json");
        copyFileToContainer(Transferable.of(config().getBytes(StandardCharsets.UTF_8), 0644), "/data/config.json");
    }

    String config() {
        StringBuilder sb = new StringBuilder("{\"listen\":\"0.0.0.0:" + HTTP_PORT + "\","
                + (ephemeral ? "\"dir\":\":memory:\",\"ephemeral\":true," : "\"dir\":\"store\","));
        sb.append("\"native_listen\":\"0.0.0.0:").append(NATIVE_PORT).append("\",");
        sb.append("\"tls\":{\"cert\":\"tls/server.pem\",\"key\":\"tls/server.key\"},");
        if (schemaText != null) {
            sb.append("\"schema\":\"schema.olv\",");
        }
        sb.append("\"jwt\":{\"issuer\":")
                .append(json(TestJwtIssuer.ISSUER))
                .append(",\"audience\":")
                .append(json(TestJwtIssuer.AUDIENCE))
                .append(",\"jwks_file\":\"jwks.json\",\"tenant_claim\":")
                .append(json(TestJwtIssuer.TENANT_CLAIM))
                .append(",\"attr_claims\":{");
        sb.append(String.join(
                ",", jwtAttrClaims.stream().map(a -> json(a) + ":" + json(a)).toList()));
        sb.append("}},");
        sb.append("\"api_keys\":[");
        boolean first = true;
        for (Key k : keys) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append("{\"sha256\":\"")
                    .append(sha256(k.secret))
                    .append("\",\"tenant\":")
                    .append(json(k.tenant));
            sb.append(",\"principal\":").append(json(k.principal)).append(",\"scopes\":[");
            sb.append(String.join(
                            ",", k.scopes.stream().map(OliviaDbContainer::json).toList()))
                    .append("],\"attrs\":{");
            sb.append(String.join(
                    ",",
                    new LinkedHashMap<>(k.attrs)
                            .entrySet().stream()
                                    .map(e -> json(e.getKey()) + ":" + json(e.getValue()))
                                    .toList()));
            sb.append("}}");
        }
        return sb.append("]}").toString();
    }

    @Override
    protected void containerIsStarted(com.github.dockerjava.api.command.InspectContainerResponse info) {
        if (ephemeral && !getLogs().contains("EPHEMERAL mode")) {
            throw new IllegalStateException(
                    "OliviaDbContainer.ephemeral(): the server did not start in its ephemeral mode"
                            + " (it needs OliviaDB 0.6.0 or newer):\n" + getLogs());
        }
        fetchCertificate();
    }

    private void fetchCertificate() {
        try {
            if (caFile == null) {
                caFile = Files.createTempFile("oliviadb-ca-", ".pem");
                caFile.toFile().deleteOnExit();
            }
            copyFileFromContainer("/data/tls/server.pem", caFile.toString());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Stops the server, gives it another schema ({@code null}: the same file or files, read again) and starts
     * it on the same data directory, ports and keys; returns when it is ready.
     */
    public OliviaDbContainer restartWith(Path olv) {
        if (ephemeral) {
            throw new IllegalStateException("restartWith: an ephemeral container forgets its data at a restart;"
                    + " use a container without ephemeral() to test a schema's evolution");
        }
        if (olv != null) {
            schemas.clear();
            schemas.add(olv);
        }
        return restartWithCurrentSchemas();
    }

    /**
     * Stops the server, gives it these schema files joined in order, and starts it on the same data directory,
     * ports and keys; returns when it is ready.
     */
    public OliviaDbContainer restartWith(Path first, Path... more) {
        if (ephemeral) {
            throw new IllegalStateException("restartWith: an ephemeral container forgets its data at a restart;"
                    + " use a container without ephemeral() to test a schema's evolution");
        }
        Objects.requireNonNull(first);
        Objects.requireNonNull(more);
        schemas.clear();
        schemas.add(first);
        for (Path p : more) {
            schemas.add(Objects.requireNonNull(p));
        }
        return restartWithCurrentSchemas();
    }

    private OliviaDbContainer restartWithCurrentSchemas() {
        if (schemas.isEmpty()) {
            throw new IllegalStateException("restartWith: the container has no schema");
        }
        this.schemaText = readSchemas(schemas);
        getDockerClient().stopContainerCmd(getContainerId()).withTimeout(10).exec();
        rewriteFiles();
        getDockerClient().startContainerCmd(getContainerId()).exec();
        try {
            getWaitStrategy().waitUntilReady(this);
        } catch (RuntimeException e) {
            throw new IllegalStateException("OliviaDB did not come up after the restart:\n" + getLogs(), e);
        }
        return this;
    }

    /** The first registered key of a principal (of the container's first tenant that has it). */
    public String key(String principal) {
        return keys(principal).get(0);
    }

    /** The first registered key of a principal in a given tenant. */
    public String key(String tenant, String principal) {
        return keys(tenant, principal).get(0);
    }

    /** All registered keys of a principal across tenants, in registration order. */
    public List<String> keys(String principal) {
        Objects.requireNonNull(principal);
        List<String> found = keys.stream()
                .filter(k -> k.principal.equals(principal))
                .map(Key::secret)
                .toList();
        if (found.isEmpty()) {
            throw new IllegalArgumentException("no key for principal " + principal);
        }
        return found;
    }

    /** All registered keys of a principal in a given tenant, in registration order. */
    public List<String> keys(String tenant, String principal) {
        Objects.requireNonNull(tenant);
        Objects.requireNonNull(principal);
        List<String> found = keys.stream()
                .filter(k -> k.tenant.equals(tenant) && k.principal.equals(principal))
                .map(Key::secret)
                .toList();
        if (found.isEmpty()) {
            throw new IllegalArgumentException("no key for " + tenant + "/" + principal);
        }
        return found;
    }

    /** The principal selected for {@link #defaultKey()} (or the first registered key's principal). */
    public String defaultPrincipal() {
        if (defaultPrincipal != null) {
            return defaultPrincipal;
        }
        if (keys.isEmpty()) {
            throw new IllegalStateException("OliviaDbContainer: give at least one key with withKey");
        }
        return keys.get(0).principal;
    }

    /** The API key used by Spring Boot {@code @ServiceConnection} (for {@link #defaultPrincipal()}). */
    public String defaultKey() {
        return key(defaultPrincipal());
    }

    /** Seed an NDJSON fixture as {@code principal} using {@link OliviaDbFixtures#DEFAULT_BATCH_SIZE}. */
    public int loadNdjson(String principal, Path fixture) {
        try (OliviaDbClient h = http(principal)) {
            return OliviaDbFixtures.loadNdjson(h, fixture);
        }
    }

    /** Seed an NDJSON fixture as {@code principal} with an explicit batch size. */
    public int loadNdjson(String principal, Path fixture, int batchSize) {
        try (OliviaDbClient h = http(principal)) {
            return OliviaDbFixtures.loadNdjson(h, fixture, batchSize);
        }
    }

    /** Seed NDJSON fixture text as {@code principal} using {@link OliviaDbFixtures#DEFAULT_BATCH_SIZE}. */
    public int loadNdjson(String principal, String ndjson) {
        try (OliviaDbClient h = http(principal)) {
            return OliviaDbFixtures.loadNdjson(h, ndjson);
        }
    }

    /** Seed NDJSON fixture text as {@code principal} with an explicit batch size. */
    public int loadNdjson(String principal, String ndjson, int batchSize) {
        try (OliviaDbClient h = http(principal)) {
            return OliviaDbFixtures.loadNdjson(h, ndjson, batchSize);
        }
    }

    /**
     * Mint a bearer JWT for a brand-new isolated tenant ({@code test-1}, {@code test-2}, ...)
     * without restarting the container, with {@code read} and {@code memory} profiles.
     */
    public TenantSession freshTenant(String principal) {
        return freshTenant(principal, Map.of(), List.of("read", "memory"));
    }

    /**
     * Mint a bearer JWT for a brand-new isolated tenant without restarting the container, with
     * custom attributes and access profiles.
     */
    public TenantSession freshTenant(String principal, Map<String, String> attrs, List<String> profiles) {
        String id = "test-" + freshTenantSeq.incrementAndGet();
        return tenant(id, principal, attrs, profiles);
    }

    /**
     * Makes the connection Spring Boot's {@code @ServiceConnection} wires (HTTP and native clients of the
     * application under test) a {@linkplain #freshTenant(String) fresh tenant} of {@code principal} instead of
     * the default principal's key: the beans of a {@code @SpringBootTest} see a tenant of their own, and the
     * test reaches the same tenant with {@link #connectionTenant()} (to seed it, say).
     */
    public OliviaDbContainer withFreshTenantConnection(String principal) {
        beforeStart("withFreshTenantConnection");
        this.connectionPrincipal = Objects.requireNonNull(principal, "principal must not be null");
        return this;
    }

    /**
     * The tenant session the connection of {@code @ServiceConnection} uses (minted at the first call), or {@code
     * null} when {@link #withFreshTenantConnection} was not given.
     */
    public synchronized TenantSession connectionTenant() {
        if (connectionPrincipal != null && connectionTenant == null) {
            connectionTenant = freshTenant(connectionPrincipal);
        }
        return connectionTenant;
    }

    /** Mint a bearer JWT session for a specific tenant without restarting the container. */
    public TenantSession tenant(String tenantId, String principal, Map<String, String> attrs, List<String> profiles) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(principal, "principal must not be null");
        String token = jwtIssuer.mint(tenantId, principal, Map.copyOf(attrs), List.copyOf(profiles));
        return new TenantSession(this, tenantId, principal, token);
    }

    /** An isolated tenant session authenticated by a JWT minted by this container's test issuer. */
    public static final class TenantSession {
        private final OliviaDbContainer container;
        private final String tenant;
        private final String principal;
        private final String token;

        TenantSession(OliviaDbContainer container, String tenant, String principal, String token) {
            this.container = container;
            this.tenant = tenant;
            this.principal = principal;
            this.token = token;
        }

        /** Returns the isolated tenant name for this session. */
        public String tenant() {
            return tenant;
        }

        /** Returns the principal name authenticated by this session's JWT. */
        public String principal() {
            return principal;
        }

        /** The bearer JWT for this tenant and principal. */
        public String token() {
            return token;
        }

        /** An HTTP client authenticated as this tenant session. */
        public OliviaDbClient http() {
            return OliviaDbClient.builder(container.httpUri())
                    .token(token)
                    .caFile(container.caFile())
                    .build();
        }

        /** A native-protocol client authenticated as this tenant session. Close it with the test. */
        public NativeClient connect() {
            return NativeClient.connectTls(
                    container.nativeHost(),
                    container.nativePort(),
                    new NativeClient.TlsOptions().caFile(container.caFile()),
                    "bearer",
                    token);
        }

        /** Seed an NDJSON fixture into this isolated tenant. */
        public int loadNdjson(Path fixture) {
            try (OliviaDbClient h = http()) {
                return OliviaDbFixtures.loadNdjson(h, fixture);
            }
        }

        /** Seed an NDJSON fixture into this isolated tenant with an explicit batch size. */
        public int loadNdjson(Path fixture, int batchSize) {
            try (OliviaDbClient h = http()) {
                return OliviaDbFixtures.loadNdjson(h, fixture, batchSize);
            }
        }

        /** Seed NDJSON fixture text into this isolated tenant. */
        public int loadNdjson(String ndjson) {
            try (OliviaDbClient h = http()) {
                return OliviaDbFixtures.loadNdjson(h, ndjson);
            }
        }

        /** Seed NDJSON fixture text into this isolated tenant with an explicit batch size. */
        public int loadNdjson(String ndjson, int batchSize) {
            try (OliviaDbClient h = http()) {
                return OliviaDbFixtures.loadNdjson(h, ndjson, batchSize);
            }
        }
    }

    /** The server's certificate (PEM), the trust anchor of {@link #connect(String)} and {@link #http(String)}. */
    public Path caFile() {
        return caFile;
    }

    /** The base URL of the network API, {@code https://localhost:PORT}. */
    public URI httpUri() {
        return URI.create("https://localhost:" + httpPort);
    }

    /** The native protocol's address on the host. */
    public String nativeHost() {
        return "localhost";
    }

    /** Returns the mapped host TCP port for the container's native TLS listener. */
    public int nativePort() {
        return nativePort;
    }

    /** A native-protocol client authenticated as the principal. Close it with the test. */
    public NativeClient connect(String principal) {
        return connectWithKey(key(principal));
    }

    /** A native-protocol client authenticated with a specific API key from {@link #keys(String)}. Close it with the test. */
    public NativeClient connectWithKey(String apiKey) {
        return NativeClient.connectTls(
                nativeHost(),
                nativePort,
                new NativeClient.TlsOptions().caFile(caFile),
                "token",
                Objects.requireNonNull(apiKey));
    }

    /** An HTTP client authenticated as the principal. */
    public OliviaDbClient http(String principal) {
        return httpWithKey(key(principal));
    }

    /** An HTTP client authenticated with a specific API key from {@link #keys(String)}. */
    public OliviaDbClient httpWithKey(String apiKey) {
        return OliviaDbClient.builder(httpUri())
                .apiKey(Objects.requireNonNull(apiKey))
                .caFile(caFile)
                .build();
    }

    /** Runs {@code oliviadb ARGS...} in the container. */
    public ExecResult cli(String... args) {
        String[] cmd = new String[args.length + 1];
        cmd[0] = "oliviadb";
        System.arraycopy(args, 0, cmd, 1, args.length);
        try {
            return execInContainer(cmd);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static String read(Path p) {
        try {
            return Files.readString(p);
        } catch (IOException e) {
            throw new UncheckedIOException("schema " + p + ": " + e.getMessage(), e);
        }
    }

    /** A port below the system's ephemeral range, free on 127.0.0.1 and ::1 (as tools/free_port.py of the repository chooses). */
    private static int freePort(int from, int to, int not) {
        for (int i = 0; i < 200; i++) {
            int p = ThreadLocalRandom.current().nextInt(from, to);
            if (p == not) {
                continue;
            }
            try (ServerSocket a = new ServerSocket(p, 1, InetAddress.getByName("127.0.0.1"))) {
                return p;
            } catch (IOException e) {
                // taken: try another
            }
        }
        throw new IllegalStateException("no free port in " + from + "-" + to);
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String json(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                default -> {
                    if (c < 0x20) {
                        b.append(String.format("\\u%04x", (int) c));
                    } else {
                        b.append(c);
                    }
                }
            }
        }
        return b.append('"').toString();
    }
}
