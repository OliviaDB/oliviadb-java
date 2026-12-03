<!-- SPDX-License-Identifier: Apache-2.0 -->
# The native library in this jar

The directories `/native/<os>-<arch>/` of this jar hold `liboliviadb_dli_jni`, OliviaDB's DL/I
library with its JNI binding, built from the OliviaDB core repository
(https://github.com/OliviaDB/oliviadb, crate `oliviadb-dli-jni`) at the release of the same
version as this jar. It is licensed under AGPL-3.0-only or OliviaDB's commercial licence
(`LICENSE.md` of that repository); its source is that repository at the release's tag.

The Java code of this jar is Apache-2.0. The jar as a whole:
`Apache-2.0 AND (AGPL-3.0-only OR LicenseRef-OliviaDB-Commercial)`.
