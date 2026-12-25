// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.kafka.connect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.kafka.common.config.Config;
import org.apache.kafka.common.config.ConfigException;
import org.junit.jupiter.api.Test;

/** What Connect's validate endpoint reports: each error against its setting (OliviaDB/oliviadb#1110). */
class ValidateTest {
    private static List<String> wrong(Config c) {
        return c.configValues().stream()
                .filter(v -> !v.errorMessages().isEmpty())
                .map(v -> v.name())
                .toList();
    }

    private static Map<String, String> with(Map<String, String> base, String... pairs) {
        Map<String, String> m = new HashMap<>(base);
        for (int i = 0; i < pairs.length; i += 2) {
            m.put(pairs[i], pairs[i + 1]);
        }
        return m;
    }

    @Test
    void theSinkReportsEachWrongSetting() {
        var sink = new OliviaDbSinkConnector();
        Map<String, String> ok = Map.of("oliviadb.url", "https://x:8443", "oliviadb.path", "Customer/{key}");
        assertEquals(List.of(), wrong(sink.validate(ok)));
        assertEquals(List.of("oliviadb.path"), wrong(sink.validate(Map.of("oliviadb.url", "https://x:8443"))));
        assertEquals(
                List.of(),
                wrong(sink.validate(Map.of("oliviadb.url", "https://x", "oliviadb.topic.t.path", "A/{key}"))));
        assertEquals(List.of("oliviadb.url"), wrong(sink.validate(with(ok, "oliviadb.url", "not a url"))));
        assertEquals(List.of("oliviadb.url"), wrong(sink.validate(with(ok, "oliviadb.url", "ftp://x"))));
        assertEquals(List.of("oliviadb.delete.field"), wrong(sink.validate(with(ok, "oliviadb.delete.field", "op"))));
        assertEquals(List.of("oliviadb.fields"), wrong(sink.validate(with(ok, "oliviadb.fields", "a=nowhere.b"))));
        assertThrows(ConfigException.class, () -> new OliviaDbSinkConfig(with(ok, "oliviadb.url", "not a url")));
    }

    @Test
    void theSourceReportsEachWrongSetting() {
        var source = new OliviaDbSourceConnector();
        Map<String, String> ok = Map.of("oliviadb.url", "https://x:8443", "oliviadb.source.paths", "Shelf/*");
        assertEquals(List.of(), wrong(source.validate(ok)));
        for (var bad : Map.of(
                        "oliviadb.url", "not a url",
                        "oliviadb.source.from", "yesterday",
                        "oliviadb.source.topic", " ",
                        "oliviadb.source.paths", " ")
                .entrySet()) {
            assertEquals(List.of(bad.getKey()), wrong(source.validate(with(ok, bad.getKey(), bad.getValue()))));
        }
        assertThrows(ConfigException.class, () -> new OliviaDbSourceConfig(with(ok, "oliviadb.source.from", "x")));
    }
}
