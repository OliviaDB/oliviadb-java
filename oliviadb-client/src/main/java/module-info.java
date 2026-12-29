// SPDX-License-Identifier: Apache-2.0
/**
 * The client of OliviaDB's network API and native protocol, and the runtime of the typed code
 * the generator writes (OliviaDB/oliviadb#103). Generated code in your own module needs
 * {@code requires com.oliviadb.client;}.
 */
module com.oliviadb.client {
    // The API types name Jackson's JsonNode and ObjectNode, so a user of the client reads them.
    requires transitive com.fasterxml.jackson.databind;
    // The typed API's @Nullable and @NullMarked (annotations only). Transitive: generated code in a
    // module names them, with `requires com.oliviadb.client;` alone (OliviaDB/oliviadb#940).
    requires static transitive org.jspecify;
    requires java.net.http;
    requires static java.compiler;

    exports com.oliviadb.client;
    exports com.oliviadb.client.dsl;
    exports com.oliviadb.client.schema;
    exports com.oliviadb.client.v2;
    exports com.oliviadb.client.model;

    // ObjectMapper.findAndRegisterModules() finds the module that reads and writes generated models.
    provides com.fasterxml.jackson.databind.Module with
            com.oliviadb.client.dsl.OliviaDbJacksonModule;

    // Jackson reads and writes the client's records (RecallResult, Fact, WatchEvent, the typed
    // values) by reflection; `internal` is not exported and no one else reflects on it.
    opens com.oliviadb.client to
            com.fasterxml.jackson.databind;
    opens com.oliviadb.client.dsl to
            com.fasterxml.jackson.databind;

    provides javax.annotation.processing.Processor with
            com.oliviadb.client.model.processor.ModelProcessor;
}
