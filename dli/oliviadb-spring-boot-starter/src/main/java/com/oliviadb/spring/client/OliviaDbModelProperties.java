// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** {@code oliviadb.model.*}: the application's classes as the model. */
@ConfigurationProperties("oliviadb.model")
public class OliviaDbModelProperties {
    /** The name of the deployed schema. Setting it turns the model on. */
    private String schema;

    /** The version of the deployed schema. */
    private int version = 1;

    /** Where the model's classes are; empty: the application's packages. */
    private List<String> packages = List.of();

    /** Returns the deployed schema name enabling the entity model, or {@code null} if disabled. */
    public String getSchema() {
        return schema;
    }

    /** Sets the deployed schema name. */
    public void setSchema(String schema) {
        this.schema = schema;
    }

    /** Returns the deployed schema version number (default {@code 1}). */
    public int getVersion() {
        return version;
    }

    /** Sets the deployed schema version number. */
    public void setVersion(int version) {
        this.version = version;
    }

    /** Returns the base packages scanned for {@code @Node} model classes (empty scans application packages). */
    public List<String> getPackages() {
        return packages;
    }

    /** Sets the base packages scanned for {@code @Node} model classes. */
    public void setPackages(List<String> packages) {
        this.packages = packages;
    }
}
