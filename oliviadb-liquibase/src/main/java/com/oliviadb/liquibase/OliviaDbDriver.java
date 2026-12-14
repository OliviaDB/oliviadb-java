// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.liquibase;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Properties;
import java.util.logging.Logger;

/**
 * Placeholder {@link Driver} for {@code oliviadb:} URLs so Liquibase's
 * {@link liquibase.database.DatabaseFactory} can resolve a driver before handing the URL to
 * {@link OliviaDbConnection} via {@link liquibase.database.ConnectionServiceFactory}.
 *
 * <p>OliviaDB's schema and agent-state APIs are served over HTTPS rather than JDBC, so
 * {@link #connect(String, Properties)} always throws {@link SQLFeatureNotSupportedException}.
 */
public final class OliviaDbDriver implements Driver {
    /** URL prefix recognised by {@link OliviaDbConnection} and {@link OliviaDbDatabase}. */
    public static final String URL_PREFIX = "oliviadb:";

    @Override
    public Connection connect(String url, Properties info) throws SQLException {
        if (!acceptsURL(url)) {
            return null;
        }
        throw new SQLFeatureNotSupportedException(
                "OliviaDB Liquibase connections use OliviaDbConnection over OliviaDbClient, not JDBC");
    }

    @Override
    public boolean acceptsURL(String url) {
        return url != null && url.startsWith(URL_PREFIX);
    }

    @Override
    public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
        return new DriverPropertyInfo[0];
    }

    @Override
    public int getMajorVersion() {
        return 0;
    }

    @Override
    public int getMinorVersion() {
        return 4;
    }

    @Override
    public boolean jdbcCompliant() {
        return false;
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        throw new SQLFeatureNotSupportedException("OliviaDbDriver does not use java.util.logging");
    }
}
