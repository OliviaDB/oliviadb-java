// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.kafka.connect;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.kafka.common.config.AbstractConfig;
import org.apache.kafka.common.config.ConfigDef;
import org.apache.kafka.common.config.ConfigException;
import org.apache.kafka.common.config.types.Password;

/** Configuration of {@link OliviaDbSinkConnector}; every key is documented in the module README. */
public final class OliviaDbSinkConfig extends AbstractConfig {
    public static final String URL = "oliviadb.url";
    public static final String API_KEY = "oliviadb.api.key";
    public static final String CA_FILE = "oliviadb.ca.file";
    public static final String PATH = "oliviadb.path";
    public static final String TOPIC_PATH_PREFIX = "oliviadb.topic.";
    public static final String TOPIC_PATH_SUFFIX = ".path";
    public static final String FIELDS = "oliviadb.fields";
    public static final String FIELDS_EXCLUDE = "oliviadb.fields.exclude";
    public static final String DELETE_ON_NULL = "oliviadb.delete.on.null";
    public static final String DELETE_FIELD = "oliviadb.delete.field";
    public static final String DELETE_VALUE = "oliviadb.delete.value";
    public static final String MAX_RETRIES = "oliviadb.max.retries";
    public static final String RETRY_BACKOFF_MS = "oliviadb.retry.backoff.ms";

    public static final ConfigDef DEF = new ConfigDef()
            .define(
                    URL,
                    ConfigDef.Type.STRING,
                    ConfigDef.NO_DEFAULT_VALUE,
                    (name, value) -> checkUrl(name, (String) value),
                    ConfigDef.Importance.HIGH,
                    "Base URL of the OliviaDB server, e.g. https://oliviadb:8443.")
            .define(
                    API_KEY,
                    ConfigDef.Type.PASSWORD,
                    null,
                    ConfigDef.Importance.HIGH,
                    "API key of a profile that may insert, update and delete the aggregates written.")
            .define(
                    CA_FILE,
                    ConfigDef.Type.STRING,
                    null,
                    ConfigDef.Importance.MEDIUM,
                    "PEM file of the server certificate to trust (a self-signed server).")
            .define(
                    PATH,
                    ConfigDef.Type.STRING,
                    null,
                    ConfigDef.Importance.HIGH,
                    "Path template of the node a record writes, e.g. Customer/{key} or Customer/{value.customer}/Order/{value.no}. Placeholders: {key}, {key.a.b}, {value.a.b}, {topic}. Each value is percent-encoded as one key part.")
            .define(
                    FIELDS,
                    ConfigDef.Type.LIST,
                    List.of(),
                    ConfigDef.Importance.HIGH,
                    "Field mapping, target=source pairs (source: value.a.b or key.a.b); a bare name means value.<name>. Empty: every top-level field of the value, under its own name.")
            .define(
                    FIELDS_EXCLUDE,
                    ConfigDef.Type.LIST,
                    List.of(),
                    ConfigDef.Importance.MEDIUM,
                    "Top-level value fields left out when no field mapping is given.")
            .define(
                    DELETE_ON_NULL,
                    ConfigDef.Type.BOOLEAN,
                    true,
                    ConfigDef.Importance.MEDIUM,
                    "A record with a null value (a tombstone) deletes the node (and everything below it).")
            .define(
                    DELETE_FIELD,
                    ConfigDef.Type.STRING,
                    null,
                    ConfigDef.Importance.MEDIUM,
                    "A value field (a.b) that marks a delete record when it equals oliviadb.delete.value, e.g. op with d (Debezium) or __deleted with true.")
            .define(
                    DELETE_VALUE,
                    ConfigDef.Type.STRING,
                    null,
                    ConfigDef.Importance.MEDIUM,
                    "The text oliviadb.delete.field has in a delete record.")
            .define(
                    MAX_RETRIES,
                    ConfigDef.Type.INT,
                    5,
                    ConfigDef.Range.atLeast(0),
                    ConfigDef.Importance.LOW,
                    "Retries of a write that failed with a retryable error before the task fails (the worker then restarts the batch).")
            .define(
                    RETRY_BACKOFF_MS,
                    ConfigDef.Type.LONG,
                    500L,
                    ConfigDef.Range.atLeast(0),
                    ConfigDef.Importance.LOW,
                    "Wait between retries, doubled each time.");

    public OliviaDbSinkConfig(Map<String, String> props) {
        super(DEF, props, false);
        crossErrors(props).forEach((name, message) -> {
            throw new ConfigException(name, props.get(name), message);
        });
        fieldMap();
    }

    /** A URL setting that is not an http(s) URL with a host is refused under its own name. */
    static void checkUrl(String name, String value) {
        if (value == null) {
            return; // the missing required setting is reported by Connect
        }
        try {
            java.net.URI u = new java.net.URI(value.trim());
            if (("http".equalsIgnoreCase(u.getScheme()) || "https".equalsIgnoreCase(u.getScheme()))
                    && u.getHost() != null) {
                return;
            }
        } catch (java.net.URISyntaxException e) {
            // said below
        }
        throw new ConfigException(name, value, "an http:// or https:// URL");
    }

    /** The rules that depend on several settings: the setting each is reported under, and why. */
    static Map<String, String> crossErrors(Map<String, String> props) {
        Map<String, String> out = new LinkedHashMap<>();
        boolean topicPath = props.keySet().stream()
                .anyMatch(k -> k.startsWith(TOPIC_PATH_PREFIX)
                        && k.endsWith(TOPIC_PATH_SUFFIX)
                        && k.length() > TOPIC_PATH_PREFIX.length() + TOPIC_PATH_SUFFIX.length());
        if (props.get(PATH) == null && !topicPath) {
            out.put(PATH, "set " + PATH + " or " + TOPIC_PATH_PREFIX + "<topic>" + TOPIC_PATH_SUFFIX);
        }
        if ((props.get(DELETE_FIELD) == null) != (props.get(DELETE_VALUE) == null)) {
            out.put(DELETE_FIELD, DELETE_FIELD + " and " + DELETE_VALUE + " go together");
        }
        return out;
    }

    /**
     * The templates (default and per topic) that read {@code {value...}}: a tombstone has no value,
     * so with {@link #DELETE_ON_NULL} on these cannot be applied to it (OliviaDB/oliviadb#686).
     */
    public List<String> templatesNeedingValue() {
        List<String> all = new ArrayList<>();
        String d = (String) originals().get(PATH);
        if (d != null) {
            all.add(d);
        }
        all.addAll(topicPaths().values());
        all.removeIf(
                t -> !java.util.regex.Pattern.compile("\\{value[.}]").matcher(t).find());
        return all;
    }

    public String url() {
        return getString(URL);
    }

    public String apiKey() {
        Password p = getPassword(API_KEY);
        return p == null ? null : p.value();
    }

    /** {@code oliviadb.topic.<topic>.path}: a template for one topic, which wins over {@link #PATH}. */
    public Map<String, String> topicPaths() {
        Map<String, String> m = new HashMap<>();
        for (var e : originals().entrySet()) {
            String k = e.getKey();
            if (k.startsWith(TOPIC_PATH_PREFIX)
                    && k.endsWith(TOPIC_PATH_SUFFIX)
                    && k.length() > TOPIC_PATH_PREFIX.length() + TOPIC_PATH_SUFFIX.length()) {
                m.put(
                        k.substring(TOPIC_PATH_PREFIX.length(), k.length() - TOPIC_PATH_SUFFIX.length()),
                        String.valueOf(e.getValue()));
            }
        }
        return m;
    }

    /** Target field to source reference, in the order given; empty when every value field is copied. */
    public Map<String, String> fieldMap() {
        Map<String, String> m = new LinkedHashMap<>();
        List<String> items = new ArrayList<>(getList(FIELDS));
        for (String item : items) {
            int eq = item.indexOf('=');
            String target = (eq < 0 ? item : item.substring(0, eq)).trim();
            String source = (eq < 0 ? "value." + target : item.substring(eq + 1)).trim();
            if (target.isEmpty()
                    || !(source.startsWith("value.")
                            || source.startsWith("key.")
                            || "key".equals(source)
                            || "value".equals(source))) {
                throw new ConfigException(FIELDS, item, "expected target=value.a.b or target=key.a.b");
            }
            if (m.put(target, source) != null) {
                throw new ConfigException(FIELDS, item, "field " + target + " is mapped twice");
            }
        }
        return m;
    }
}
