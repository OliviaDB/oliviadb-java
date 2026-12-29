// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.schema;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Tools around the emitted text: {@code oliviadb schema plan} against the deployed schema, the
 * opt-in, development-only deploy, and a command line
 * ({@code java -cp ... com.oliviadb.client.schema.SchemaTools NAME VERSION CLASS... [--out FILE]
 * [--plan DEPLOYED]}).
 */
public final class SchemaTools {
    /** The environment variable that switches {@link #deployDev} on. */
    public static final String DEV_DEPLOY_ENV = "OLIVIADB_DEV_AUTO_DEPLOY";

    private SchemaTools() {}

    /** What {@code oliviadb schema plan} said: its exit code (0 accepted, 2 refused) and text. */
    public record Plan(int code, String text) {}

    /** The command: {@code oliviadb} when null and {@code OLIVIADB_CLI} is not set. */
    private static String cli(String oliviadb) {
        if (oliviadb != null) {
            return oliviadb;
        }
        String env = System.getenv("OLIVIADB_CLI");
        return env != null ? env : "oliviadb";
    }

    /** {@code oliviadb schema plan} of the text against a deployed schema file or store. */
    public static Plan plan(String olv, Path deployed, String oliviadb) {
        try {
            Path dir = Files.createTempDirectory("olv-plan");
            try {
                Path file = dir.resolve("new.olv");
                Files.writeString(file, olv, StandardCharsets.UTF_8);
                Process p = new ProcessBuilder(
                                cli(oliviadb), "schema", "plan", file.toString(), "--against", deployed.toString())
                        .redirectErrorStream(true)
                        .start();
                String text = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                return new Plan(p.waitFor(), text);
            } finally {
                Files.deleteIfExists(dir.resolve("new.olv"));
                Files.deleteIfExists(dir);
            }
        } catch (IOException e) {
            throw new SchemaException("cannot run " + cli(oliviadb) + " (set OLIVIADB_CLI): " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SchemaException("interrupted", e);
        }
    }

    /**
     * DEVELOPMENT ONLY. Writes the text to {@code target} (the file a development server names as
     * its {@code schema}) when {@code OLIVIADB_DEV_AUTO_DEPLOY=1} is set and the plan against the
     * file already there has no breaking change; throws {@link SchemaException.DeployRefused}
     * otherwise. Returns whether it wrote. Production goes through {@code oliviadb schema plan}
     * and a reviewed deploy.
     */
    public static boolean deployDev(String olv, Path target, String oliviadb) {
        if (!"1".equals(System.getenv(DEV_DEPLOY_ENV))) {
            throw new SchemaException.DeployRefused(
                    "dev auto-deploy is off: set " + DEV_DEPLOY_ENV + "=1 (development only)");
        }
        return deployDevOptedIn(olv, target, oliviadb);
    }

    /**
     * The deploy of {@link #deployDev} for a caller that carries its own explicit opt-in (the Maven
     * goal's {@code oliviadb.devAutoDeploy}): DEVELOPMENT ONLY, and only after that opt-in was checked.
     */
    public static boolean deployDevOptedIn(String olv, Path target, String oliviadb) {
        try {
            if (Files.exists(target)) {
                Plan p = plan(olv, target, oliviadb);
                if (p.code() != 0) {
                    throw new SchemaException.DeployRefused("schema plan refused the change:\n" + p.text());
                }
                if (Files.readString(target, StandardCharsets.UTF_8).equals(olv)) {
                    return false;
                }
            }
            Files.writeString(target, olv, StandardCharsets.UTF_8);
            return true;
        } catch (IOException e) {
            throw new SchemaException(target + ": " + e.getMessage(), e);
        }
    }

    /** The command line; returns the exit code (0 ok, 1 failure, 2 usage, 3 schema/plan refused). */
    public static int run(String[] args) {
        final String usage = "usage: SchemaTools NAME VERSION CLASS... [--out FILE] [--plan DEPLOYED]";
        String out = null;
        String planAgainst = null;
        java.util.List<String> rest = new java.util.ArrayList<>();
        java.util.Iterator<String> it = java.util.Arrays.asList(args).iterator();
        while (it.hasNext()) {
            String a = it.next();
            if ("--help".equals(a) || "-h".equals(a)) {
                System.out.println(usage);
                return 0;
            }
            if ("--out".equals(a) || "--plan".equals(a)) {
                if (!it.hasNext()) {
                    System.err.println("oliviadb schema: " + a + " needs a value");
                    return 2;
                }
                String v = it.next();
                if ("--out".equals(a)) {
                    out = v;
                } else {
                    planAgainst = v;
                }
            } else if (a.startsWith("-")) {
                System.err.println("oliviadb schema: unknown argument " + a);
                System.err.println(usage);
                return 2;
            } else {
                rest.add(a);
            }
        }
        if (rest.size() < 3) {
            System.err.println(usage);
            return 2;
        }
        int version;
        try {
            version = Integer.parseInt(rest.get(1));
        } catch (NumberFormatException e) {
            System.err.println("oliviadb schema: version must be an integer: " + rest.get(1));
            return 2;
        }
        Class<?>[] classes = new Class<?>[rest.size() - 2];
        try {
            for (int i = 2; i < rest.size(); i++) {
                classes[i - 2] = Class.forName(rest.get(i));
            }
            String olv = SchemaEmitter.emit(rest.get(0), version, classes);
            if (out != null) {
                Files.writeString(Path.of(out), olv, StandardCharsets.UTF_8);
            } else {
                System.out.print(olv);
            }
            if (planAgainst != null) {
                Plan p = plan(olv, Path.of(planAgainst), null);
                (out != null ? System.out : System.err).print(p.text());
                return p.code();
            }
            return 0;
        } catch (ClassNotFoundException | IOException e) {
            System.err.println("oliviadb schema: " + e.getMessage());
            return 1;
        } catch (SchemaException e) {
            System.err.println("oliviadb schema: " + e.getMessage());
            return e.getCause() instanceof IOException ? 1 : 3;
        }
    }

    /** CLI entry point delegating to {@link #run(String[])} and exiting with its status code. */
    public static void main(String[] args) {
        System.exit(run(args));
    }
}
