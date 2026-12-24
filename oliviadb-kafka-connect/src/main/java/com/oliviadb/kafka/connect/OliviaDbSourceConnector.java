// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.kafka.connect;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.kafka.common.config.ConfigDef;
import org.apache.kafka.connect.connector.Task;
import org.apache.kafka.connect.source.SourceConnector;

/**
 * Publishes the change stream of OliviaDB aggregates on Kafka topics (README of this module).
 * One task: the stream has one position, and the changes of a path stay in order.
 */
public final class OliviaDbSourceConnector extends SourceConnector {
    private Map<String, String> props;

    @Override
    public void start(Map<String, String> props) {
        new OliviaDbSourceConfig(props); // refuse a bad configuration before any task starts
        this.props = Map.copyOf(props);
    }

    @Override
    public Class<? extends Task> taskClass() {
        return OliviaDbSourceTask.class;
    }

    @Override
    public List<Map<String, String>> taskConfigs(int maxTasks) {
        List<Map<String, String>> out = new ArrayList<>();
        out.add(props);
        return out;
    }

    @Override
    public void stop() {}

    @Override
    public ConfigDef config() {
        return OliviaDbSourceConfig.DEF;
    }

    @Override
    public String version() {
        return "0.6.12";
    }
}
