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

## Replace a whole database in one call

A host that sets a database to a given content before a program runs (a test harness seeding it
for each case, a reorganisation reloading it) gives the segments in hierarchic sequence:

```java
var records = List.of(new SegmentRecord("CUST", image1), new SegmentRecord("ACCT", image2));
sys.checkRecords("BANKDB", records, Runtime.ASCII_BE);    // validates, writes nothing; the count
sys.replaceRecords("BANKDB", records, Runtime.ASCII_BE);  // the same checks, then one atomic swap
List<SegmentRecord> rows = sys.exportRecords("BANKDB");  // the committed segments, in order
sys.exportDatabase("BANKDB", Path.of("bankdb.unload"));         // an unload file (oliviadb_export)
other.importDatabase("BANKDB", Path.of("bankdb.unload"), Runtime.ASCII_BE); // into an empty store (oliviadb_import)
```

The records are validated first (segment names, parent types, duplicate keys, secondary index
entries) with the database untouched; then the old content is replaced in one commit, so an
error leaves the old content and a crash the old or the new one. Programs scheduled on the store
may go on; their next call sees the new content. The keys are the sequence fields of the images.
The three calls work on the library's own store, not in client mode (`IllegalStateException`),
and need C ABI 20 (OliviaDB 0.5.5).

## Through a server (client mode)

With OliviaDB 0.1.1 (C ABI 14) a program can run its calls in an `oliviadb-server` that holds the
store, beside other programs and network clients, isolated from them by the server's locks:

```java
ConnectOptions o = new ConnectOptions().key(apiKey).caFile("ca.pem");
try (OliviaDbSystem sys = OliviaDbSystem.connect("dli.example.com:7655", o)) {  // or "unix:/path"
    sys.loadLibrary(Path.of("dli"));                       // checked against the server's library
    // schedule and call as above; a lost connection throws DliException.LostException,
    // then prog.outcome() says whether that program's last commit point committed (sys.outcome()
    // throws rather than choose between several programs)
}
```

`OliviaDbSystem.open` binds to a server too when `OLIVIADB_DLI_SERVER` is set. See
<https://docs.olivia-db.com/> ("DL/I programs").

## Errors

A failed call of the library is a `LibraryException` (an `IllegalStateException`); its `status()` is the HTTP
status a DL/I server refused with. Two have a class of their own: `StoreDamagedException` (the store's directory
is damaged or incomplete: restore it, do not try again; `path()` is the directory or file the library names) and `ForbiddenException` (403), whose `scope()` is the
missing one, `oliviadb.read` or `oliviadb.write`. A database mapped with `mapDatabase` whose directory holds a store's files but no `CURRENT` is refused by the
mapping (a library of 0.7.1 or later; an earlier one refuses the first `schedule` that uses it). A
mapped directory that does not exist is a new, empty database: check the path before you map it.

The package's `Runtime` (the data representation) and `Path` (a segment path) have the names of
`java.lang.Runtime` and `java.nio.file.Path`: in a file that uses both, import them one by one instead
of `com.oliviadb.dli.*`, or write the full name.

## Who holds the lock

A call that needs a lock another program holds is retried (`lockWait`) and then throws
`DliException.LockWaitException`. A host with locks of its own needs to know who holds it, to see
a deadlock that goes through both kinds of lock (C ABI 23):

```java
DliProgram a = system.schedule("CUSTPSB", Runtime.ASCII_BE).owner("A");
DliProgram b = system.schedule("CUSTPSB", Runtime.ASCII_BE).owner("B").lockWait(0, 0);
// ... a changes customer 0001 ...
try {
    b.pcb(1).call("GHU", io, "CUSTOMER(CUSTNO   =0001)");
} catch (DliException.LockWaitException e) {
    e.holders();   // ["A"]: owners, or DliProgram objects when none was given
}
b.waitingFor();    // the same question at any later time: the holder can change
```

It names the programs that hold a lock the call needs and the programs queued before it (as
PostgreSQL's `pg_blocking_pids` does); both keep the call waiting. An empty list: nothing blocks
it any more, make the call again. A program that makes another call instead of repeating the
refused one gives up its place in the queue; one that neither calls again nor ends keeps it and
is named. Cycles among DL/I programs alone need none of this: the call that would close one ends
with `U0777`. In client mode a call waits in the server and never throws `LockWaitException`, so
the host cannot see such a cycle there; the server's lock wait limit is the way out.

## Release notes

What DL/I does is the native library's, so the notes of the OliviaDB core releases
(<https://github.com/OliviaDB/oliviadb/releases>) apply to the library in the jar. The binding's
own changes are in [CHANGELOG.md](https://github.com/OliviaDB/oliviadb-java/blob/main/CHANGELOG.md).
The pom names the repository (`<url>`, `<scm>`) and the issue tracker (`<issueManagement>`).

## Licence

The jar is Apache-2.0 (`LICENSE`). That covers the Java code and the native library
`liboliviadb_dli_jni` (Linux x86-64 and aarch64, macOS arm64 and x86-64, under `/native/`),
which is built from the OliviaDB core, also Apache-2.0 (see `NOTICE-NATIVE.md`).

## The native library

The library is taken from, in order: the file the system property `oliviadb.jni.lib` names, the
file the environment variable `OLIVIADB_JNI_LIB` names, the jar's copy for the platform (written
to a temporary file and loaded from there), the library path.
