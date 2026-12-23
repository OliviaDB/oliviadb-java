<!-- SPDX-License-Identifier: Apache-2.0 -->
# The native library in this jar

The directories `/native/<os>-<arch>/` of this jar hold `liboliviadb_embedded_jni`, OliviaDB's embedded aggregates
library (the aggregate engine in the process) with its JNI binding, built from the OliviaDB core repository
(https://github.com/OliviaDB/oliviadb, crate `oliviadb-embedded-jni`) at the release of the same
version as this jar. It is licensed under Apache-2.0 like the Java code
(`LICENSE` of that repository); its source is that repository at the release's tag, and the
crates linked into it and their licences are in `THIRD_PARTY-NATIVE.md` beside this file. The jar as a whole is
`Apache-2.0`.
