// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.kafka.connect;

import java.util.List;
import java.util.Map;
import org.apache.kafka.common.config.AbstractConfig;
import org.apache.kafka.common.config.ConfigDef;
import org.apache.kafka.common.config.ConfigException;
import org.apache.kafka.common.config.types.Password;

/** Configuration of {@link OliviaDbSourceConnector}; every key is documented in the module README. */
public final class OliviaDbSourceConfig extends AbstractConfig {
    /** Base URL of the OliviaDB server (required). */
    public static final String URL = OliviaDbSinkConfig.URL;
    /** API key secret with a watch grant on every configured path. */
    public static final String API_KEY = OliviaDbSinkConfig.API_KEY;
    /** Path to a PEM certificate authority bundle for TLS verification. */
    public static final String CA_FILE = OliviaDbSinkConfig.CA_FILE;
    /** Comma-separated list of OliviaDB change-stream paths to watch (required). */
    public static final String PATHS = "oliviadb.source.paths";
    /** Target Kafka topic template (default {@code "{aggregate}"}). */
    public static final String TOPIC = "oliviadb.source.topic";
    /** Initial stream position when no offset is stored ({@code "now"} or {@code "start"}; default {@code "now"}). */
    public static final String FROM = "oliviadb.source.from";
    /** Maximum change records returned per Connect poll (1 to 10,000; default {@code 500}). */
    public static final String BATCH = "oliviadb.source.batch.size";
    /** Maximum milliseconds a poll waits for the first change (default {@code 500}). */
    public static final String POLL_MS = "oliviadb.source.poll.ms";
    /** Delay in milliseconds before reconnecting a closed or failed change stream (default {@code 1000}). */
    public static final String RECONNECT_MS = "oliviadb.source.reconnect.backoff.ms";

    /** Kafka Connect {@link ConfigDef} describing and validating all source properties. */
    public static final ConfigDef DEF = new ConfigDef()
            .define(
                    URL,
                    ConfigDef.Type.STRING,
                    ConfigDef.NO_DEFAULT_VALUE,
                    (name, value) -> OliviaDbSinkConfig.checkUrl(name, (String) value),
                    ConfigDef.Importance.HIGH,
                    "Base URL of the OliviaDB server, e.g. https://oliviadb:8443.")
            .define(
                    API_KEY,
                    ConfigDef.Type.PASSWORD,
                    null,
                    ConfigDef.Importance.HIGH,
                    "API key of a profile with a watch grant on every path read.")
            .define(
                    CA_FILE,
                    ConfigDef.Type.STRING,
                    null,
                    ConfigDef.Importance.MEDIUM,
                    "PEM file of the server certificate to trust (a self-signed server).")
            .define(
                    PATHS,
                    ConfigDef.Type.LIST,
                    ConfigDef.NO_DEFAULT_VALUE,
                    (name, value) -> {
                        if (value != null
                                && ((List<?>) value)
                                        .stream().allMatch(p -> p.toString().isBlank())) {
                            throw new ConfigException(name, value, "name at least one path");
                        }
                    },
                    ConfigDef.Importance.HIGH,
                    "Paths of the change stream, e.g. Customer/*,Account/*/Entry (a prefix, or * in a key position).")
            .define(
                    TOPIC,
                    ConfigDef.Type.STRING,
                    "{aggregate}",
                    (name, value) -> {
                        if (value != null && value.toString().isBlank()) {
                            throw new ConfigException(name, value, "a topic name or template");
                        }
                    },
                    ConfigDef.Importance.HIGH,
                    "Topic template of a change: {aggregate} is the first segment of its path, {op} its operation. Default: the aggregate's name.")
            .define(
                    FROM,
                    ConfigDef.Type.STRING,
                    "now",
                    ConfigDef.ValidString.in("now", "start"),
                    ConfigDef.Importance.MEDIUM,
                    "Where the stream starts when Connect has no stored position: now (changes after the connector starts) or start (every change the server still keeps).")
            .define(
                    BATCH,
                    ConfigDef.Type.INT,
                    500,
                    ConfigDef.Range.between(1, 10_000),
                    ConfigDef.Importance.LOW,
                    "The most records one poll returns.")
            .define(
                    POLL_MS,
                    ConfigDef.Type.LONG,
                    500L,
                    ConfigDef.Range.atLeast(1),
                    ConfigDef.Importance.LOW,
                    "How long a poll waits for the first change.")
            .define(
                    RECONNECT_MS,
                    ConfigDef.Type.LONG,
                    1000L,
                    ConfigDef.Range.atLeast(1),
                    ConfigDef.Importance.LOW,
                    "Pause before the stream is opened again after it ended or failed.");

    /** Parses and validates source connector properties; throws {@link ConfigException} on invalid settings. */
    public OliviaDbSourceConfig(Map<String, String> props) {
        super(DEF, props, false);
    }

    /** Returns the configured OliviaDB server base URL. */
    public String url() {
        return getString(URL);
    }

    /** Returns the configured API key secret, or {@code null} if unset. */
    public String apiKey() {
        Password p = getPassword(API_KEY);
        return p == null ? null : p.value();
    }

    /** Returns the trimmed, non-empty list of watched change-stream paths. */
    public List<String> paths() {
        return getList(PATHS).stream()
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }
}
