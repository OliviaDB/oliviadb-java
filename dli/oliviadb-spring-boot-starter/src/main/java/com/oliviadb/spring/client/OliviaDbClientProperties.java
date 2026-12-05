// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import org.springframework.boot.context.properties.ConfigurationProperties;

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

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public String getNativeAddress() {
        return nativeAddress;
    }

    public void setNativeAddress(String nativeAddress) {
        this.nativeAddress = nativeAddress;
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    public String getToken() {
        return token;
    }

    public void setToken(String token) {
        this.token = token;
    }

    public String getCaFile() {
        return caFile;
    }

    public void setCaFile(String caFile) {
        this.caFile = caFile;
    }

    public String getServerName() {
        return serverName;
    }

    public void setServerName(String serverName) {
        this.serverName = serverName;
    }

    public String getDbClass() {
        return dbClass;
    }

    public void setDbClass(String dbClass) {
        this.dbClass = dbClass;
    }
}
