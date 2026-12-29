// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.cobol4j;

import com.oliviadb.dli.DliProgram;
import com.oliviadb.dli.OliviaDbSystem;
import com.oliviadb.dli.Runtime;
import java.nio.file.Path;
import jp.osscons.opensourcecobol.libcobj.call.CobolResolve;
import jp.osscons.opensourcecobol.libcobj.call.CobolRunnable;
import jp.osscons.opensourcecobol.libcobj.common.CobolUtil;
import jp.osscons.opensourcecobol.libcobj.data.CobolDecimal;

/**
 * Runs a COBOL 4J program as a DL/I batch program: opens the store, schedules the PSB, calls the
 * program with the PCBs as its {@code USING} list and, when it returns, commits and ends the
 * scheduling. The program ends with {@code GOBACK}: {@code STOP RUN} of 4J ends the JVM at once.
 *
 * <p>usage: {@code java -cp libcobj.jar:oliviadb-dli.jar:oliviadb-cobol4j.jar:CLASSES
 * com.oliviadb.cobol4j.Runner STORE LIBRARY PSB PROGRAM} with {@code COB_PACKAGE_PATH=com.oliviadb.cobol4j}; LIBRARY is the
 * directory with the DBD ({@code *.dbd}) and PSB ({@code *.psb}) sources. The exit
 * status is the program's {@code RETURN-CODE}.
 */
public final class Runner {
    private Runner() {}

    /** Entry point: expects four arguments ({@code STORE LIBRARY PSB PROGRAM}) and exits with the COBOL {@code RETURN-CODE}. */
    public static void main(String[] args) {
        if (args.length != 4) {
            System.err.println("usage: Runner STORE-DIRECTORY LIBRARY-DIRECTORY PSB-NAME PROGRAM");
            System.exit(2);
        }
        int rc;
        try (OliviaDbSystem sys = OliviaDbSystem.open(Path.of(args[0]))) {
            define(sys, Path.of(args[1]));
            rc = run(sys, args[2], args[3]);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        System.exit(rc);
    }

    /** Define the DBDs (*.dbd) of the library directory, then its PSBs (*.psb). */
    private static void define(OliviaDbSystem sys, Path library) throws java.io.IOException {
        for (String ext : new String[] {".dbd", ".psb"}) {
            try (java.util.stream.Stream<Path> files = java.nio.file.Files.list(library)) {
                for (Path f : files.filter(f -> f.getFileName().toString().endsWith(ext))
                        .sorted()
                        .toList()) {
                    sys.define(java.nio.file.Files.readString(f));
                }
            }
        }
    }

    private static int run(OliviaDbSystem sys, String psb, String name) {
        try (DliProgram prog = sys.schedule(psb, Runtime.ASCII_BE)) {
            CobolUtil.cob_init(new String[0], false);
            CobolDecimal.cobInitNumeric();
            CobolResolve.cobolInitCall(); // reads COB_PACKAGE_PATH, which the 4J run time does not read by itself
            DliSession session = DliSession.install(prog);
            CobolRunnable program = CobolResolve.resolve(null, name);
            int rc = program.run(session.pcbs());
            prog.sync();
            return rc;
        }
    }
}
