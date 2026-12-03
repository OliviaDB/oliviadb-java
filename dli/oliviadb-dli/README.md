<!-- SPDX-License-Identifier: Apache-2.0 -->
# oliviadb-dli (Java)

DL/I calls from Java on OliviaDB, Maven artifact `com.olivia-db:oliviadb-dli`: open a store,
import DBDGEN and PSBGEN source, schedule a program on a PSB and make its calls through its PCBs
(`Pcb.call` returns the status as a ported program checks it; `getUnique`, `insert`, ... throw
`DliException` for anything but blank).

```java
try (OliviaDbSystem sys = OliviaDbSystem.open(Path.of("store"))) {
    sys.loadLibrary(Path.of("dli"));                       // PARTDB.dbd, PARTPSB.psb
    try (DliProgram prog = sys.schedule("PARTPSB", Runtime.ASCII_BE)) {
        byte[] io = new byte[prog.pcb(1).ioSize()];
        DliStatus st = prog.pcb(1).call("GU", io, "PART    (PARTNO  = P00001)");
    }                                                      // close: commit
}
```

## Through a server (client mode)

With OliviaDB 0.1.1 (C ABI 14) a program can run its calls in an `oliviadb-server` that holds the
store, beside other programs and network clients, isolated from them by the server's locks:

```java
ConnectOptions o = new ConnectOptions().key(apiKey).caFile("ca.pem");
try (OliviaDbSystem sys = OliviaDbSystem.connect("dli.example.com:7655", o)) {  // or "unix:/path"
    sys.loadLibrary(Path.of("dli"));                       // checked against the server's library
    // schedule and call as above; a lost connection throws DliException.LostException,
    // then sys.outcome() says whether the last commit point committed
}
```

`OliviaDbSystem.open` binds to a server too when `OLIVIADB_DLI_SERVER` is set. See
<https://docs.olivia-db.com/> ("DL/I programs").

## Licence

The Java code is Apache-2.0. The jar also contains the native library `liboliviadb_dli_jni`
(Linux x86-64 and aarch64, macOS arm64 and x86-64, under `/native/`), which is licensed under
AGPL-3.0-only or OliviaDB's commercial licence. The jar as a whole is therefore
`Apache-2.0 AND (AGPL-3.0-only OR LicenseRef-OliviaDB-Commercial)`: using it in a program is
using the AGPL-licensed library, unless you have OliviaDB's commercial licence.

## The native library

The library is taken from, in order: the file the system property `oliviadb.jni.lib` names, the
file the environment variable `OLIVIADB_JNI_LIB` names, the jar's copy for the platform (written
to a temporary file and loaded from there), the library path.
