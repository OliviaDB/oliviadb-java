// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.sql;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.dli.OliviaDbSystem;
import com.oliviadb.dli.ScriptDriver;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.ServerSocket;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * The SQL projection through the PostgreSQL JDBC driver: the {@code oliviadb-sql-server} binary
 * serves a replica holding the ul1 database as the suite's LOAD step builds it (run here
 * through the Java DL/I API and the open JNI library); the rows the
 * driver reads are the segments the reference run's READ step printed, decoded here from
 * their bytes (code page 037, packed decimal). Rights (SENSEG, SENFLD, ROWS, MASK), the
 * refusal of writes, database metadata, prepared statements in text and binary transfer.
 */
@EnabledIfEnvironmentVariable(named = "OLIVIADB_IMS_REF", matches = ".+")
class JdbcTest {
    static final Charset EBCDIC = Charset.forName("IBM037");
    static Process server;
    static Path dir;
    static int port;

    static final String ALL = String.join(
            "\n",
            "         PCB   TYPE=DB,DBDNAME=UDB1,PROCOPT=G,KEYLEN=20",
            "         SENSEG NAME=CUST,PARENT=0",
            "         SENSEG NAME=ACCT,PARENT=CUST",
            "         SENSEG NAME=TXN,PARENT=ACCT",
            "         SENSEG NAME=NOTE,PARENT=CUST",
            "         PSBGEN LANG=COBOL,PSBNAME=SQLALL",
            "         ROWS  DBDNAME=UDB1,ALL=YES",
            "         END",
            "");

    static final String TELLER = String.join(
            "\n",
            "         PCB   TYPE=DB,DBDNAME=UDB1,PROCOPT=G,KEYLEN=20",
            "         SENSEG NAME=CUST,PARENT=0",
            "         SENFLD NAME=CNO,START=1",
            "         SENSEG NAME=ACCT,PARENT=CUST",
            "         PSBGEN LANG=COBOL,PSBNAME=SQLLIM",
            "         ROWS  DBDNAME=UDB1,SEGMENT=CUST,FIELD=CNO,OP=NE,VALUE=$USER.H",
            "         MASK  DBDNAME=UDB1,SEGMENT=ACCT,FIELD=BAL,HOW=REDACT",
            "         END",
            "");

    static Path ref() {
        return Path.of(System.getenv("OLIVIADB_IMS_REF"));
    }

    @BeforeAll
    static void start() throws Exception {
        dir = Files.createTempDirectory("oliviadb-sql-jdbc");
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        Files.writeString(dir.resolve("all.psb"), ALL);
        Files.writeString(dir.resolve("teller.psb"), TELLER);
        String cfg = """
                {"listen": "127.0.0.1:%d", "replica": "replica", "library": "%s",
                 "users": [
                   {"name": "analyst", "password": "plain:s3cret", "psb": "all.psb"},
                   {"name": "teller", "password": "plain:t3ller", "psb": "teller.psb", "profile": true, "attrs": {"h": "C00002"}, "scan_rows": 1000}
                 ]}""".formatted(port, ref().resolve("oracle/ims/suites/ul1"));
        // The replica holds the ul1 database as the suite's LOAD step builds it (the reference
        // run's READ step, which the expected rows come from, read the database that step
        // built), through the open DL/I layer; the server opens it as it is.
        Path ul1 = ref().resolve("oracle/ims/suites/ul1");
        try (OliviaDbSystem sys = OliviaDbSystem.open(dir.resolve("replica"), true)) {
            sys.loadLibrary(ul1);
            ScriptDriver.load(sys, "UL1PSBL", Files.readString(ul1.resolve("LOAD.txt")));
        }
        Files.writeString(dir.resolve("sql.json"), cfg);
        Path log = dir.resolve("server.log");
        ProcessBuilder pb = new ProcessBuilder(
                        System.getProperty("oliviadb.sql.server"),
                        "--config",
                        dir.resolve("sql.json").toString())
                .redirectErrorStream(true)
                .redirectOutput(log.toFile());
        pb.environment().put("OLIVIADB_SQL_LOG", "1");
        server = pb.start();
        System.err.println("oliviadb-sql-server log: " + log);
        long end = System.currentTimeMillis() + 300_000; // generous: a loaded machine starts slowly
        while (!Files.readString(log).contains("listening on")) {
            assertTrue(server.isAlive(), () -> "server ended: " + read(log));
            assertTrue(System.currentTimeMillis() < end, "server did not start");
            Thread.sleep(50);
        }
    }

    static String read(Path p) {
        try {
            return Files.readString(p);
        } catch (IOException e) {
            return e.toString();
        }
    }

    @AfterAll
    static void stop() throws Exception {
        if (server != null) {
            server.destroy();
            server.waitFor(10, TimeUnit.SECONDS);
        }
    }

    static Connection connect(String user, String password, String extra) throws SQLException {
        Properties p = new Properties();
        p.setProperty("user", user);
        p.setProperty("password", password);
        return DriverManager.getConnection(
                "jdbc:postgresql://127.0.0.1:" + port + "/oliviadb?sslmode=disable" + extra, p);
    }

    /** A segment the reference run's READ step printed: name, I/O area, concatenated key. */
    record Seg(String name, byte[] data, byte[] key) {}

    static List<Seg> reference() throws IOException {
        String j = Files.readString(ref().resolve("oracle/golden/ims/ul1.json"));
        String read = j.substring(j.indexOf("\"READ\""));
        Matcher m =
                Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(read.substring(read.indexOf("\"sysout\"") + 9));
        List<Seg> out = new ArrayList<>();
        String seg = null;
        byte[] data = null;
        while (m.find()) {
            String l = m.group(1);
            if (l.startsWith("GN   [GB]") || l.startsWith("DLIDR2 CALLS")) {
                break;
            }
            if (l.startsWith("GN   [")) {
                seg = l.substring(10, 18).trim();
            } else if (l.startsWith("     X")) {
                data = HexFormat.of().parseHex(l.substring(6));
            } else if (l.startsWith("     K") && seg != null) {
                out.add(new Seg(seg, data, HexFormat.of().parseHex(l.substring(6))));
                seg = null;
            }
        }
        return out;
    }

    static String text(byte[] b, int from, int to) {
        return chars(b, from, to).stripTrailing();
    }

    /**
     * A character field as the SQL projection gives it: {@code character(n)}, padded with blanks
     * to the field's length (PostgreSQL documentation 8.3, "Character Types": values of type
     * character are physically padded with spaces to the specified width n).
     */
    static String chars(byte[] b, int from, int to) {
        return new String(Arrays.copyOfRange(b, from, to), EBCDIC);
    }

    /** Packed decimal: two digits a byte, the sign in the last half byte (D negative). */
    static BigDecimal packed(byte[] b, int from, int to, int scale) {
        StringBuilder d = new StringBuilder();
        for (int i = from; i < to; i++) {
            d.append((b[i] >> 4) & 15);
            if (i + 1 < to) {
                d.append(b[i] & 15);
            }
        }
        BigDecimal v = new BigDecimal(new java.math.BigInteger(d.toString()), scale);
        return (b[to - 1] & 15) == 0xD ? v.negate() : v;
    }

    @Test
    void rowsAreTheReferenceSegments() throws Exception {
        List<Seg> want = reference();
        try (Connection c = connect("analyst", "s3cret", "")) {
            List<String> custs = new ArrayList<>();
            try (Statement st = c.createStatement();
                    ResultSet rs = st.executeQuery("SELECT cno, cname FROM udb1.cust")) {
                while (rs.next()) {
                    custs.add(rs.getString(1) + "|" + rs.getString("cname"));
                }
            }
            assertEquals(
                    want.stream()
                            .filter(s -> "CUST".equals(s.name()))
                            .map(s -> text(s.data(), 0, 6) + "|" + chars(s.data(), 6, 20))
                            .toList(),
                    custs);
            // A prepared statement, run often enough for the driver to switch to a named
            // server-side statement and binary transfer.
            try (PreparedStatement ps =
                    c.prepareStatement("SELECT ano, bal FROM udb1.acct WHERE cust_cno = ? ORDER BY ano")) {
                for (int round = 0; round < 7; round++) {
                    for (String cno : List.of("C00001", "C00002", "C00003")) {
                        ps.setString(1, cno);
                        List<String> got = new ArrayList<>();
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                got.add(rs.getString(1) + "|" + rs.getBigDecimal(2));
                            }
                        }
                        List<String> exp = want.stream()
                                .filter(s -> "ACCT".equals(s.name())
                                        && text(s.key(), 0, 6).equals(cno))
                                .map(s -> text(s.data(), 0, 4) + "|" + packed(s.data(), 4, 10, 0))
                                .toList();
                        assertEquals(exp, got, cno + " round " + round);
                    }
                }
            }
            // Twins of a non-unique key: their occurrence is in the key.
            try (PreparedStatement ps =
                    c.prepareStatement("SELECT tdate, seq FROM txn WHERE cust_cno = ? AND acct_ano = ? AND seq > ?")) {
                ps.setString(1, "C00001");
                ps.setString(2, "A001");
                ps.setInt(3, 1);
                List<String> got = new ArrayList<>();
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        got.add(rs.getString(1) + "/" + rs.getInt(2));
                    }
                }
                // The reference's transactions of C00001 A001 by date, with their occurrence.
                List<String> exp = new ArrayList<>();
                java.util.Map<String, Integer> n = new java.util.HashMap<>();
                for (Seg s : want) {
                    if (!"TXN".equals(s.name()) || !"C00001A001".equals(text(s.key(), 0, 10))) {
                        continue;
                    }
                    String d = text(s.data(), 0, 8);
                    int k = n.merge(d, 1, Integer::sum);
                    if (k > 1) {
                        exp.add(d + "/" + k);
                    }
                }
                assertEquals(exp, got);
            }
        }
    }

    @Test
    void metadataDescribesTablesAndKeys() throws Exception {
        try (Connection c = connect("analyst", "s3cret", "")) {
            try (Statement st = c.createStatement();
                    ResultSet rs = st.executeQuery("SELECT * FROM udb1.acct WHERE cust_cno = 'C00001'")) {
                ResultSetMetaData md = rs.getMetaData();
                assertEquals(3, md.getColumnCount());
                assertEquals("cust_cno", md.getColumnName(1));
                // character(n): the JDBC type CHAR (PostgreSQL documentation 8.3).
                assertEquals(Types.CHAR, md.getColumnType(1));
                assertEquals(6, md.getPrecision(1));
                assertEquals(Types.NUMERIC, md.getColumnType(3));
                assertEquals(11, md.getPrecision(3));
                assertEquals(0, md.getScale(3));
            }
            DatabaseMetaData md = c.getMetaData();
            try (ResultSet rs = c.createStatement().executeQuery("SHOW transaction_read_only")) {
                assertTrue(rs.next());
                assertEquals("on", rs.getString(1));
            }
            List<String> tables = new ArrayList<>();
            try (ResultSet rs = md.getTables(null, "udb1", "%", new String[] {"TABLE"})) {
                while (rs.next()) {
                    tables.add(rs.getString("TABLE_SCHEM") + "." + rs.getString("TABLE_NAME"));
                }
            }
            assertEquals(List.of("udb1.acct", "udb1.cust", "udb1.note", "udb1.txn"), tables);
            List<String> cols = new ArrayList<>();
            try (ResultSet rs = md.getColumns(null, "udb1", "txn", "%")) {
                while (rs.next()) {
                    cols.add(rs.getString("COLUMN_NAME") + ":" + rs.getString("TYPE_NAME") + ":"
                            + rs.getInt("COLUMN_SIZE"));
                }
            }
            // character(n) is named bpchar in the catalog (PostgreSQL documentation 8.3, Table 8.5).
            assertEquals(List.of("cust_cno:bpchar:6", "acct_ano:bpchar:4", "tdate:bpchar:8", "seq:int4:10"), cols);
            List<String> pk = new ArrayList<>();
            try (ResultSet rs = md.getPrimaryKeys(null, "udb1", "txn")) {
                while (rs.next()) {
                    pk.add(rs.getShort("KEY_SEQ") + ":" + rs.getString("COLUMN_NAME"));
                }
            }
            assertEquals(List.of("1:cust_cno", "2:acct_ano", "3:tdate", "4:seq"), pk);
            List<String> fk = new ArrayList<>();
            try (ResultSet rs = md.getImportedKeys(null, "udb1", "txn")) {
                while (rs.next()) {
                    fk.add(rs.getString("PKTABLE_NAME") + "." + rs.getString("PKCOLUMN_NAME") + "="
                            + rs.getString("FKCOLUMN_NAME"));
                }
            }
            assertEquals(List.of("acct.cust_cno=cust_cno", "acct.ano=acct_ano"), fk);
        }
    }

    @Test
    void writesAreRefusedAndRightsHold() throws Exception {
        List<Seg> want = reference();
        try (Connection c = connect("analyst", "s3cret", "")) {
            SQLException e = assertThrows(
                    SQLException.class, () -> c.createStatement().executeUpdate("UPDATE udb1.acct SET bal = 0"));
            assertEquals("25006", e.getSQLState());
            c.setReadOnly(true);
            c.setAutoCommit(false);
            try (ResultSet rs = c.createStatement().executeQuery("SELECT count(*) FROM udb1.cust")) {
                assertTrue(rs.next());
                assertEquals(want.stream().filter(s -> "CUST".equals(s.name())).count(), rs.getLong(1));
            }
            c.commit();
        }
        try (Connection c = connect("teller", "t3ller", "")) {
            assertEquals(
                    "42703",
                    assertThrows(SQLException.class, () -> c.createStatement().executeQuery("SELECT cname FROM cust"))
                            .getSQLState());
            assertEquals(
                    "42P01",
                    assertThrows(SQLException.class, () -> c.createStatement().executeQuery("SELECT * FROM txn"))
                            .getSQLState());
            List<String> got = new ArrayList<>();
            try (ResultSet rs = c.createStatement().executeQuery("SELECT cust_cno, ano, bal FROM acct")) {
                while (rs.next()) {
                    got.add(rs.getString(1) + "|" + rs.getString(2) + "|" + rs.getString(3));
                }
            }
            List<String> exp = want.stream()
                    .filter(s -> "ACCT".equals(s.name()) && !"C00002".equals(text(s.key(), 0, 6)))
                    .map(s -> text(s.key(), 0, 6) + "|" + text(s.data(), 0, 4) + "|[masked]")
                    .toList();
            assertEquals(exp, got);
            List<String> plan = new ArrayList<>();
            try (ResultSet rs = c.createStatement().executeQuery("EXPLAIN SELECT * FROM acct WHERE ano = 'A001'")) {
                while (rs.next()) {
                    plan.add(rs.getString(1));
                }
            }
            assertEquals("Seq Scan on udb1.acct", plan.get(0));
            assertTrue(
                    plan.contains("Limits: a scan without a key reads at most 1000 rows; time limit 30000 ms"),
                    plan.toString());
        }
        // EXPLAIN needs the profile right (core docs/observability.md); analyst has none: SQLSTATE 42501.
        try (Connection c = connect("analyst", "s3cret", "")) {
            assertEquals(
                    "42501",
                    assertThrows(
                                    SQLException.class,
                                    () -> c.createStatement().executeQuery("EXPLAIN SELECT * FROM udb1.cust"))
                            .getSQLState());
        }
        assertEquals(
                "28P01",
                assertThrows(SQLException.class, () -> connect("teller", "wrong", ""))
                        .getSQLState());
    }
}
