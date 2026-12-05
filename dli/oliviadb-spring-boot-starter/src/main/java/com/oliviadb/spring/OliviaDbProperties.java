// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** {@code oliviadb.*} settings. */
@ConfigurationProperties("oliviadb")
public class OliviaDbProperties {
    /** The store directory. */
    private String dataDir;
    /** Where the DBD and PSB sources are: a resource location ({@code classpath:dli/}, {@code file:/etc/oliviadb/lib/}); every *.dbd, then every *.psb. */
    private String library = "classpath:dli/";
    /** EBCDIC, ASCII_BE or ASCII_LE. */
    private String runtime = "EBCDIC";
    /** Every commit durable when it returns. */
    private boolean sync = true;
    /** Online region semantics (ROLB backs out and goes on). */
    private boolean online;
    /** HALDB partitions as DBRC command text (INIT.DB ... TYPHALDB, INIT.PART ...). */
    private String partitions;
    /** HALDB control statements (DD DFSHALDB). */
    private String haldbControl;
    /** Calls that wait for another program's lock: retries and pause in milliseconds. */
    private int lockWaitRetries = 1000;

    private long lockWaitMillis = 5;
    /**
     * Randomizing modules for HDAM and PHDAM databases: module name as RMNAME= gives it (or
     * {@code [*]} for every module not named) to {@code OLVHASH1}, OliviaDB's own module. A
     * database whose module is registered neither way is refused when first used.
     */
    private java.util.Map<String, String> randomizers = new java.util.LinkedHashMap<>();

    public String getDataDir() {
        return dataDir;
    }

    public void setDataDir(String v) {
        dataDir = v;
    }

    public String getLibrary() {
        return library;
    }

    public void setLibrary(String v) {
        library = v;
    }

    public String getRuntime() {
        return runtime;
    }

    public void setRuntime(String v) {
        runtime = v;
    }

    public boolean isSync() {
        return sync;
    }

    public void setSync(boolean v) {
        sync = v;
    }

    public boolean isOnline() {
        return online;
    }

    public void setOnline(boolean v) {
        online = v;
    }

    public String getPartitions() {
        return partitions;
    }

    public void setPartitions(String v) {
        partitions = v;
    }

    public String getHaldbControl() {
        return haldbControl;
    }

    public void setHaldbControl(String v) {
        haldbControl = v;
    }

    public int getLockWaitRetries() {
        return lockWaitRetries;
    }

    public void setLockWaitRetries(int v) {
        lockWaitRetries = v;
    }

    public long getLockWaitMillis() {
        return lockWaitMillis;
    }

    public void setLockWaitMillis(long v) {
        lockWaitMillis = v;
    }

    public java.util.Map<String, String> getRandomizers() {
        return randomizers;
    }

    public void setRandomizers(java.util.Map<String, String> v) {
        randomizers = v;
    }
}
