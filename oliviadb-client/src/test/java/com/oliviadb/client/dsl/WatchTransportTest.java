// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.dsl;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.StringWriter;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;

/**
 * Issue 36: a watch that the transport cannot serve does not compile. The batch ({@code send}) is
 * an HTTP request and the stream is the native protocol's, so each is offered by one kind of typed
 * client only. The test compiles snippets with the compiler of the JDK and reads its errors.
 */
class WatchTransportTest {
    static final class Source extends SimpleJavaFileObject {
        private final String code;

        Source(String name, String code) {
            super(URI.create("string:///" + name.replace('.', '/') + ".java"), Kind.SOURCE);
            this.code = code;
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return code;
        }
    }

    /** The compiler's errors for a method body that has {@code h} (HttpDb), {@code n} (NativeDb) and {@code w}. */
    static List<String> errors(String body) throws IOException {
        JavaCompiler jc = ToolProvider.getSystemJavaCompiler();
        DiagnosticCollector<JavaFileObject> d = new DiagnosticCollector<>();
        Path out = Files.createTempDirectory("watch-transport");
        try {
            String code = "import com.oliviadb.client.dsl.*;\n"
                    + "class T { static void f(HttpDb h, NativeDb n, CanWatch<Object> w) throws Exception {\n"
                    + body + "\n} }";
            jc.getTask(
                            new StringWriter(),
                            null,
                            d,
                            List.of("-classpath", System.getProperty("java.class.path"), "-d", out.toString()),
                            null,
                            List.of(new Source("T", code)))
                    .call();
            return d.getDiagnostics().stream()
                    .filter(x -> x.getKind() == Diagnostic.Kind.ERROR)
                    .map(x -> x.getMessage(null))
                    .toList();
        } finally {
            Files.walk(out)
                    .sorted(java.util.Comparator.reverseOrder())
                    .forEach(p -> p.toFile().delete());
        }
    }

    @Test
    void aBatchOverTheNativeProtocolDoesNotCompile() throws Exception {
        List<String> e = errors("n.watch(w).from(\"start\").send();");
        assertEquals(1, e.size(), e.toString());
        assertTrue(e.get(0).contains("send"), e.get(0));
    }

    @Test
    void aStreamOverHttpDoesNotCompile() throws Exception {
        List<String> e = errors("h.watch(w).from(\"start\").stream();");
        assertEquals(1, e.size(), e.toString());
        assertTrue(e.get(0).contains("stream"), e.get(0));
    }

    @Test
    void theBatchOverHttpAndTheStreamOverNativeCompile() throws Exception {
        assertEquals(
                List.of(), errors("h.watch(w).from(\"start\").limit(10).send(); n.watch(w).from(\"now\").stream();"));
    }

    @Test
    void eachWatchExposesAFlowPublisherOfItsTypedChanges() throws Exception {
        assertEquals(List.of(), errors("""
                java.util.concurrent.Flow.Publisher<Change<Object>> live = n.watch(w).from("now").publisher(16);
                java.util.concurrent.Flow.Publisher<Change<Object>> catchUp = h.watch(w).from("start").publisher();
                """));
    }

    @Test
    void aPlainDbHasNoWatchAtAll() throws Exception {
        List<String> e = errors("Db d = h; d.watch(w);");
        assertEquals(1, e.size(), e.toString());
    }
}
