// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

/**
 * {@code oliviadb.client.*}: the server the typed client talks to, over HTTP ({@code url}) or the
 * native protocol over TLS ({@code native-address}); with both, the native protocol is used for
 * the {@code Db} and HTTP for the health check.
 */
@ConfigurationProperties(prefix = "oliviadb.client")
public class OliviaDbClientProperties {
    /**
     * The server's HTTP base URI ({@code https://db.example.com:8080}); the nodes of a high-availability pair
     * separated by commas, or as a list.
     */
    private String url;
    /** host:port of the server's native protocol listener (TLS, ALPN oliviadb/1). */
    private String nativeAddress;
    /** Connect and authenticate at startup; false defers the first connection until needed. */
    private boolean connectOnStart = true;
    /** An API key (sent as {@code Authorization: Token}); or {@link #token}. */
    private String apiKey;
    /** A bearer token (JWT) instead of an API key. */
    private String token;
    /**
     * The id of a Spring Security OAuth2 client registration ({@code client_credentials}) that gives the token, asked
     * again when it ends.
     */
    private String oauth2RegistrationId;
    /** A PEM file of the CA that signed the server's certificate (else the JDK's trusted roots). */
    private String caFile;
    /** The name the server's certificate must carry (else the host of the address). */
    private String serverName;
    /**
     * The generated {@code Db} class to create ({@code oliviadb codegen --lang java}: {@code
     * <package>.<Schema>Db}); else {@code com.oliviadb.client.dsl.Db}.
     */
    private String dbClass;
    /**
     * What to do at startup when the server serves another schema name or version than the one the
     * {@code db-class} was generated from (needs {@code url}): {@code off}, {@code warn} (log) or
     * {@code fail} (the application does not start).
     */
    private String schemaCheck = "warn";
    /**
     * How long a request that was not done is tried again before the caller gets the error (the client's default is
     * 15s); {@code 0} leaves the count of attempts alone.
     */
    private Duration retryFor;
    /** The timeout of one request (the client's default is 30s). */
    private Duration timeout;

    private static String optional(String value) {
        return StringUtils.hasText(value) ? value : null;
    }

    /** Returns the configured HTTP base URL (or comma-separated HA pair URLs), or {@code null}. */
    public String getUrl() {
        return url;
    }

    /** Sets the HTTP base URL (or comma-separated HA pair URLs); blank text is treated as {@code null}. */
    public void setUrl(String url) {
        this.url = optional(url);
    }

    /** Returns the native protocol {@code host:port} listener address, or {@code null}. */
    public String getNativeAddress() {
        return nativeAddress;
    }

    /** Sets the native protocol {@code host:port} listener address. */
    public void setNativeAddress(String nativeAddress) {
        this.nativeAddress = optional(nativeAddress);
    }

    /** Returns whether the native client connects and authenticates eagerly at startup (default {@code true}). */
    public boolean isConnectOnStart() {
        return connectOnStart;
    }

    /** Sets whether the native client connects eagerly at startup. */
    public void setConnectOnStart(boolean connectOnStart) {
        this.connectOnStart = connectOnStart;
    }

    /** Returns the API key secret sent via {@code Authorization: Token}, or {@code null}. */
    public String getApiKey() {
        return apiKey;
    }

    /** Sets the API key secret. */
    public void setApiKey(String apiKey) {
        this.apiKey = optional(apiKey);
    }

    /** Returns the static bearer JWT token, or {@code null}. */
    public String getToken() {
        return token;
    }

    /** Sets the static bearer JWT token. */
    public void setToken(String token) {
        this.token = optional(token);
    }

    /** Returns the Spring Security OAuth2 client registration id for bearer tokens, or {@code null}. */
    public String getOauth2RegistrationId() {
        return oauth2RegistrationId;
    }

    /** Sets the Spring Security OAuth2 client registration id. */
    public void setOauth2RegistrationId(String oauth2RegistrationId) {
        this.oauth2RegistrationId = optional(oauth2RegistrationId);
    }

    /** Returns the PEM CA bundle path for TLS verification, or {@code null} to use the JDK truststore. */
    public String getCaFile() {
        return caFile;
    }

    /** Sets the PEM CA bundle path for TLS verification. */
    public void setCaFile(String caFile) {
        this.caFile = optional(caFile);
    }

    /** Returns the expected TLS server name override (SNI / certificate hostname), or {@code null}. */
    public String getServerName() {
        return serverName;
    }

    /** Sets the expected TLS server name override. */
    public void setServerName(String serverName) {
        this.serverName = optional(serverName);
    }

    /** Returns the startup schema compatibility policy ({@code off}, {@code warn}, or {@code fail}; default {@code warn}). */
    public String getSchemaCheck() {
        return schemaCheck;
    }

    /** Sets the startup schema compatibility policy ({@code off}, {@code warn}, or {@code fail}). */
    public void setSchemaCheck(String schemaCheck) {
        this.schemaCheck = optional(schemaCheck) == null ? "warn" : schemaCheck;
    }

    /** Returns the fully qualified generated {@code Db} class name to expose as a bean, or {@code null}. */
    public String getDbClass() {
        return dbClass;
    }

    /** Sets the fully qualified generated {@code Db} class name. */
    public void setDbClass(String dbClass) {
        this.dbClass = optional(dbClass);
    }

    /** Returns how long a request that was not done is tried again, or {@code null} for the client's default. */
    public Duration getRetryFor() {
        return retryFor;
    }

    /** Sets how long a request that was not done is tried again. */
    public void setRetryFor(Duration retryFor) {
        this.retryFor = retryFor;
    }

    /** Returns the timeout of one request, or {@code null} for the client's default. */
    public Duration getTimeout() {
        return timeout;
    }

    /** Sets the timeout of one request. */
    public void setTimeout(Duration timeout) {
        this.timeout = timeout;
    }
}
