// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.liquibase;

import com.oliviadb.client.OliviaDbClient;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Driver;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import liquibase.database.Database;
import liquibase.database.DatabaseConnection;
import liquibase.exception.DatabaseException;
import liquibase.servicelocator.PrioritizedService;

/**
 * Liquibase {@link DatabaseConnection} backed by {@link OliviaDbClient}.
 *
 * <p>Supports two construction modes:
 *
 * <ol>
 *   <li><b>URL discovery</b> (Liquibase CLI, Maven plugin, {@code DatabaseFactory.openDatabase}):
 *       URLs of the form {@code oliviadb:https://host:port[?param=value&...]}. Query parameters
 *       and driver properties recognised: {@code caFile}, {@code cli}, {@code store}, {@code
 *       schemaFile}, {@code namespace}, {@code apiKey}, {@code token}. Standard Liquibase {@code
 *       password} is treated as an API key (or OAuth bearer token when {@code user} is {@code
 *       token} or {@code bearer}); if omitted, {@code OLIVIADB_KEY} or {@code OLIVIADB_API_KEY}
 *       from the environment is used.
 *   <li><b>Programmatic</b>: wrap an existing {@link OliviaDbClient} (for example from {@code
 *       OliviaDbContainer.http(...)} or a Spring bean) together with a {@link SchemaDeployer}.
 * </ol>
 */
public final class OliviaDbConnection implements DatabaseConnection {
    private static final String DEFAULT_NAMESPACE = "liquibase";

    private OliviaDbClient client;
    private boolean ownsClient;
    private URI baseUri;
    private String rawUrl;
    private String connectionUserName;
    private SchemaDeployer schemaDeployer;
    private List<String> namespacePrefix = List.of(DEFAULT_NAMESPACE);
    private boolean closed;

    /** Zero-argument constructor required by Liquibase's {@link java.util.ServiceLoader}. */
    public OliviaDbConnection() {}

    /**
     * Programmatic connection wrapping an existing {@link OliviaDbClient}; closing this connection
     * does not close the caller's client.
     */
    public OliviaDbConnection(OliviaDbClient client, URI baseUri) {
        this(client, baseUri, null, List.of(DEFAULT_NAMESPACE));
    }

    /**
     * Programmatic connection wrapping an existing {@link OliviaDbClient} with an explicit
     * {@link SchemaDeployer}.
     */
    public OliviaDbConnection(OliviaDbClient client, URI baseUri, SchemaDeployer schemaDeployer) {
        this(client, baseUri, schemaDeployer, List.of(DEFAULT_NAMESPACE));
    }

    /**
     * Programmatic connection wrapping an existing {@link OliviaDbClient}, {@link SchemaDeployer},
     * and agent-state namespace prefix for Liquibase metadata.
     */
    public OliviaDbConnection(
            OliviaDbClient client, URI baseUri, SchemaDeployer schemaDeployer, List<String> namespacePrefix) {
        this.client = Objects.requireNonNull(client, "client");
        this.baseUri = Objects.requireNonNull(baseUri, "baseUri");
        this.ownsClient = false;
        this.schemaDeployer = schemaDeployer;
        this.namespacePrefix = validateNamespace(namespacePrefix);
        this.rawUrl = formatVisibleUrl(baseUri, this.namespacePrefix);
    }

    @Override
    public int getPriority() {
        return PrioritizedService.PRIORITY_DATABASE;
    }

    @Override
    public boolean supports(String url) {
        return url != null && url.startsWith(OliviaDbDriver.URL_PREFIX);
    }

    @Override
    public void open(String url, Driver driverObject, Properties driverProperties) throws DatabaseException {
        if (!supports(url)) {
            throw new DatabaseException("Unsupported OliviaDB Liquibase URL: " + url);
        }
        String remainder = url.substring(OliviaDbDriver.URL_PREFIX.length());
        if (remainder.isEmpty()) {
            throw new DatabaseException("OliviaDB URL must include the server URI, e.g. oliviadb:https://host:8443");
        }
        String uriPart;
        Map<String, String> params = new LinkedHashMap<>();
        int q = remainder.indexOf('?');
        if (q >= 0) {
            uriPart = remainder.substring(0, q);
            parseQuery(remainder.substring(q + 1), params);
        } else {
            uriPart = remainder;
        }
        URI parsed;
        try {
            parsed = URI.create(uriPart);
        } catch (IllegalArgumentException e) {
            throw new DatabaseException("Invalid OliviaDB server URI in " + uriPart + ": " + e.getMessage(), e);
        }
        if (parsed.getScheme() == null
                || (!"http".equalsIgnoreCase(parsed.getScheme()) && !"https".equalsIgnoreCase(parsed.getScheme()))
                || parsed.getHost() == null) {
            throw new DatabaseException("OliviaDB URL must target an http(s) server, got: " + uriPart);
        }

        Properties props = driverProperties == null ? new Properties() : driverProperties;
        String user = props.getProperty("user");
        String password = props.getProperty("password");
        String token = firstNonBlank(props.getProperty("token"), params.get("token"));
        String apiKey = firstNonBlank(props.getProperty("apiKey"), params.get("apiKey"));
        if (token == null && apiKey == null && password != null && !password.isBlank()) {
            if ("token".equalsIgnoreCase(user) || "bearer".equalsIgnoreCase(user)) {
                token = password;
            } else {
                apiKey = password;
            }
        }
        if (token == null && apiKey == null) {
            apiKey = firstNonBlank(System.getenv("OLIVIADB_KEY"), System.getenv("OLIVIADB_API_KEY"));
        }
        if (token == null && apiKey == null) {
            throw new DatabaseException(
                    "OliviaDB connection requires an API key or bearer token (Liquibase password, apiKey/token"
                            + " property, or OLIVIADB_KEY / OLIVIADB_API_KEY)");
        }

        OliviaDbClient.Builder builder = OliviaDbClient.builder(parsed);
        if (token != null) {
            builder.token(token);
        } else {
            builder.apiKey(apiKey);
        }
        String caFile =
                firstNonBlank(props.getProperty("caFile"), params.get("caFile"), System.getenv("OLIVIADB_CA_FILE"));
        if (caFile != null) {
            builder.caFile(Path.of(caFile));
        }
        try {
            this.client = builder.build();
        } catch (RuntimeException e) {
            throw new DatabaseException("Failed to build OliviaDbClient: " + e.getMessage(), e);
        }
        this.ownsClient = true;
        this.baseUri = parsed;
        this.rawUrl = OliviaDbDriver.URL_PREFIX + parsed;
        this.connectionUserName = user == null || user.isBlank() ? "oliviadb" : user;

        String ns = firstNonBlank(props.getProperty("namespace"), params.get("namespace"));
        if (ns != null) {
            this.namespacePrefix = parseNamespace(ns);
        }
        this.rawUrl = formatVisibleUrl(parsed, this.namespacePrefix);

        String cli = firstNonBlank(props.getProperty("cli"), params.get("cli"), System.getenv("OLIVIADB_CLI"));
        String store = firstNonBlank(props.getProperty("store"), params.get("store"), System.getenv("OLIVIADB_STORE"));
        String schemaFile = firstNonBlank(
                props.getProperty("schemaFile"), params.get("schemaFile"), System.getenv("OLIVIADB_SCHEMA_FILE"));
        if (cli != null || store != null || schemaFile != null) {
            CliSchemaDeployer.Builder db = CliSchemaDeployer.builder();
            if (cli != null) {
                db.cliBinary(cli);
            }
            if (store != null) {
                db.storeDir(Path.of(store));
            }
            if (schemaFile != null) {
                db.schemaFile(Path.of(schemaFile));
            }
            this.schemaDeployer = db.build();
        }
        this.closed = false;
    }

    /** The underlying {@link OliviaDbClient}. */
    public OliviaDbClient client() {
        if (client == null || closed) {
            throw new IllegalStateException("OliviaDbConnection is not open");
        }
        return client;
    }

    /** Base URI of the OliviaDB server (without credentials or query parameters). */
    public URI baseUri() {
        return baseUri;
    }

    /** Configured {@link SchemaDeployer}, or {@code null} if none was configured on the connection. */
    public SchemaDeployer schemaDeployer() {
        return schemaDeployer;
    }

    /** Replace or install a {@link SchemaDeployer} on this connection. */
    public void setSchemaDeployer(SchemaDeployer schemaDeployer) {
        this.schemaDeployer = schemaDeployer;
    }

    /** Agent-state namespace prefix for Liquibase's lock, changelog history, and schema baseline. */
    public List<String> namespacePrefix() {
        return namespacePrefix;
    }

    @Override
    public void close() throws DatabaseException {
        if (!closed) {
            closed = true;
            if (ownsClient && client != null) {
                client.close();
            }
        }
    }

    @Override
    public void commit() {
        // Each OliviaDB HTTP call or /v1/txn request commits atomically on the server.
    }

    @Override
    public boolean getAutoCommit() {
        return true;
    }

    @Override
    public String getCatalog() {
        return String.join("/", namespacePrefix);
    }

    @Override
    public String nativeSQL(String sql) {
        return sql;
    }

    @Override
    public void rollback() {
        // OliviaDB HTTP operations do not hold open cross-request JDBC transactions.
    }

    @Override
    public void setAutoCommit(boolean autoCommit) {
        // No-op: OliviaDB commits each request atomically.
    }

    @Override
    public String getDatabaseProductName() {
        return "OliviaDB";
    }

    @Override
    public String getDatabaseProductVersion() {
        return VERSION;
    }

    @Override
    public int getDatabaseMajorVersion() {
        return versionPart(0);
    }

    @Override
    public int getDatabaseMinorVersion() {
        return versionPart(1);
    }

    private static int versionPart(int i) {
        return Integer.parseInt(VERSION.split("[.-]")[i]);
    }

    /** The version of this library, which is released with the server of the same number. */
    private static final String VERSION = version();

    private static String version() {
        try (InputStream in = OliviaDbConnection.class.getResourceAsStream("version.properties")) {
            Properties p = new Properties();
            p.load(Objects.requireNonNull(in, "version.properties"));
            return p.getProperty("version");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public String getURL() {
        return rawUrl;
    }

    @Override
    public String getVisibleUrl() {
        return rawUrl;
    }

    @Override
    public String getConnectionUserName() {
        return connectionUserName == null ? "oliviadb" : connectionUserName;
    }

    @Override
    public boolean isClosed() {
        return closed || client == null;
    }

    @Override
    public void attached(Database database) {
        // Nothing to configure on attach.
    }

    static List<String> parseNamespace(String raw) {
        List<String> parts = new ArrayList<>();
        for (String seg : raw.split("/")) {
            if (!seg.isBlank()) {
                parts.add(seg.trim());
            }
        }
        return validateNamespace(parts);
    }

    private static List<String> validateNamespace(List<String> ns) {
        if (ns == null || ns.isEmpty()) {
            throw new IllegalArgumentException("Liquibase agent-state namespace prefix must not be empty");
        }
        for (String seg : ns) {
            if (seg == null || seg.isBlank()) {
                throw new IllegalArgumentException("Liquibase agent-state namespace segment must not be blank");
            }
        }
        return List.copyOf(ns);
    }

    private static void parseQuery(String query, Map<String, String> out) {
        if (query.isEmpty()) {
            return;
        }
        for (String pair : query.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String k = URLDecoder.decode(eq >= 0 ? pair.substring(0, eq) : pair, StandardCharsets.UTF_8);
            String v = eq >= 0 ? URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8) : "";
            out.put(k, v);
        }
    }

    private static String formatVisibleUrl(URI baseUri, List<String> namespacePrefix) {
        String base = OliviaDbDriver.URL_PREFIX + baseUri;
        if (List.of(DEFAULT_NAMESPACE).equals(namespacePrefix)) {
            return base;
        }
        return base + "?namespace=" + String.join("/", namespacePrefix);
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
    }
}
