<!-- SPDX-License-Identifier: Apache-2.0 -->
# oliviadb-cobol4j

`CALL 'CBLTDLI'` of programs compiled with [opensource COBOL 4J](https://github.com/opensourcecobol/opensourcecobol4j)
on an OliviaDB store (OliviaDB/oliviadb#673). `com.oliviadb.cobol4j.CBLTDLI` is a `CobolRunnable` that the 4J run
time finds through `COB_PACKAGE_PATH=com.oliviadb.cobol4j`; `com.oliviadb.cobol4j.Runner` opens the store, defines the DBDs
and PSBs of a directory, schedules the PSB and calls the COBOL program with the PCBs as its `USING` list. The compiled
program is not changed. Documentation (in the core repository): `docs/cobol4j.md`.

The module compiles against `libcobj.jar` of 4J (LGPL-3.0, not on Maven Central, never bundled, so this module is not
published) and is built only with `-Dlibcobj.jar`:

```sh
export OLIVIADB_JNI_LIB=/path/to/liboliviadb_dli_jni.dylib
export COBJ=/path/to/cobj COB_CONFIG_DIR=... COB_COPY_DIR=...      # the compiler, as its install sets them
mvn -f dli/pom.xml -Dlibcobj.jar=/path/to/libcobj.jar -pl oliviadb-cobol4j -am test
```

`Cobol4jTest` compiles `src/test/cobol/DLIDEMO.cbl` with `cobj` and runs it; without `COBJ` it is skipped.
