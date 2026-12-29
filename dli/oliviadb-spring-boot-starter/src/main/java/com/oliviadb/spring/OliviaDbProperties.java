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

    /** Returns the store directory path ({@code oliviadb.data-dir}). */
    public String getDataDir() {
        return dataDir;
    }

    /** Sets the store directory path ({@code oliviadb.data-dir}). */
    public void setDataDir(String v) {
        dataDir = v;
    }

    /** Returns the DBD/PSB library resource location (default {@code classpath:dli/}). */
    public String getLibrary() {
        return library;
    }

    /** Sets the DBD/PSB library resource location. */
    public void setLibrary(String v) {
        library = v;
    }

    /** Returns the DL/I runtime encoding name ({@code EBCDIC}, {@code ASCII_BE}, or {@code ASCII_LE}; default {@code EBCDIC}). */
    public String getRuntime() {
        return runtime;
    }

    /** Sets the DL/I runtime encoding name. */
    public void setRuntime(String v) {
        runtime = v;
    }

    /** Returns whether every commit is synced durably before returning (default {@code true}). */
    public boolean isSync() {
        return sync;
    }

    /** Sets whether commits sync durably before returning. */
    public void setSync(boolean v) {
        sync = v;
    }

    /** Returns whether online region semantics ({@code ROLB} backs out and continues) are enabled (default {@code false}). */
    public boolean isOnline() {
        return online;
    }

    /** Sets whether online region semantics are enabled. */
    public void setOnline(boolean v) {
        online = v;
    }

    /** Returns DBRC HALDB partition definition text, or {@code null} if unset. */
    public String getPartitions() {
        return partitions;
    }

    /** Sets DBRC HALDB partition definition text. */
    public void setPartitions(String v) {
        partitions = v;
    }

    /** Returns HALDB control statement text ({@code DFSHALDB}), or {@code null} if unset. */
    public String getHaldbControl() {
        return haldbControl;
    }

    /** Sets HALDB control statement text ({@code DFSHALDB}). */
    public void setHaldbControl(String v) {
        haldbControl = v;
    }

    /** Returns the maximum number of lock-wait retries per DL/I call (default {@code 1000}). */
    public int getLockWaitRetries() {
        return lockWaitRetries;
    }

    /** Sets the maximum number of lock-wait retries per DL/I call. */
    public void setLockWaitRetries(int v) {
        lockWaitRetries = v;
    }

    /** Returns the delay between lock-wait retries in milliseconds (default {@code 5}). */
    public long getLockWaitMillis() {
        return lockWaitMillis;
    }

    /** Sets the delay between lock-wait retries in milliseconds. */
    public void setLockWaitMillis(long v) {
        lockWaitMillis = v;
    }

    /** Returns the map of HDAM/PHDAM randomizer module names to implementations (e.g. {@code OLVHASH1}). */
    public java.util.Map<String, String> getRandomizers() {
        return randomizers;
    }

    /** Sets the map of HDAM/PHDAM randomizer module names to implementations. */
    public void setRandomizers(java.util.Map<String, String> v) {
        randomizers = v;
    }
}
