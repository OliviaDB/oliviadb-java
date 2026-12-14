// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

/**
 * {@code oliviadb.client.*}: the server the typed client talks to, over HTTP ({@code url}) or the
 * native protocol over TLS ({@code native-address}); with both, the native protocol is used for
 * the {@code Db} and HTTP for the health check.
 */
@ConfigurationProperties(prefix = "oliviadb.client")
public class OliviaDbClientProperties {
    /** The server's HTTP base URI ({@code https://db.example.com:8080}). */
    private String url;
    /** host:port of the server's native protocol listener (TLS, ALPN oliviadb/1). */
    private String nativeAddress;
    /** Connect and authenticate at startup; false defers the first connection until needed. */
    private boolean connectOnStart = true;
    /** An API key (sent as {@code Authorization: Token}); or {@link #token}. */
    private String apiKey;
    /** A bearer token (JWT) instead of an API key. */
    private String token;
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

    private static String optional(String value) {
        return StringUtils.hasText(value) ? value : null;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = optional(url);
    }

    public String getNativeAddress() {
        return nativeAddress;
    }

    public void setNativeAddress(String nativeAddress) {
        this.nativeAddress = optional(nativeAddress);
    }

    public boolean isConnectOnStart() {
        return connectOnStart;
    }

    public void setConnectOnStart(boolean connectOnStart) {
        this.connectOnStart = connectOnStart;
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = optional(apiKey);
    }

    public String getToken() {
        return token;
    }

    public void setToken(String token) {
        this.token = optional(token);
    }

    public String getCaFile() {
        return caFile;
    }

    public void setCaFile(String caFile) {
        this.caFile = optional(caFile);
    }

    public String getServerName() {
        return serverName;
    }

    public void setServerName(String serverName) {
        this.serverName = optional(serverName);
    }

    public String getSchemaCheck() {
        return schemaCheck;
    }

    public void setSchemaCheck(String schemaCheck) {
        this.schemaCheck = optional(schemaCheck) == null ? "warn" : schemaCheck;
    }

    public String getDbClass() {
        return dbClass;
    }

    public void setDbClass(String dbClass) {
        this.dbClass = optional(dbClass);
    }
}
