// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.kafka.connect;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.kafka.common.config.ConfigDef;
import org.apache.kafka.connect.connector.Task;
import org.apache.kafka.connect.sink.SinkConnector;

/** Writes the records of Kafka topics into OliviaDB aggregates (README of this module). */
public final class OliviaDbSinkConnector extends SinkConnector {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(OliviaDbSinkConnector.class);
    private Map<String, String> props;

    @Override
    public void start(Map<String, String> props) {
        var config = new OliviaDbSinkConfig(props); // refuse a bad configuration here, before any task starts
        if (config.getBoolean(OliviaDbSinkConfig.DELETE_ON_NULL)) {
            for (String t : config.templatesNeedingValue()) {
                LOG.warn(
                        "{} is true but the path template {} reads {value...}: a tombstone has no value, so it"
                                + " cannot be applied (the task fails, or the record goes to the dead-letter queue and"
                                + " the node is not deleted). Build the path from {key} to delete on tombstones, or"
                                + " use {} and {} for delete markers in the value.",
                        OliviaDbSinkConfig.DELETE_ON_NULL,
                        t,
                        OliviaDbSinkConfig.DELETE_FIELD,
                        OliviaDbSinkConfig.DELETE_VALUE);
            }
        }
        this.props = Map.copyOf(props);
    }

    @Override
    public Class<? extends Task> taskClass() {
        return OliviaDbSinkTask.class;
    }

    @Override
    public List<Map<String, String>> taskConfigs(int maxTasks) {
        List<Map<String, String>> out = new ArrayList<>();
        for (int i = 0; i < Math.max(1, maxTasks); i++) {
            out.add(props);
        }
        return out;
    }

    @Override
    public void stop() {}

    @Override
    public ConfigDef config() {
        return OliviaDbSinkConfig.DEF;
    }

    @Override
    public String version() {
        return "0.6.13";
    }
}
