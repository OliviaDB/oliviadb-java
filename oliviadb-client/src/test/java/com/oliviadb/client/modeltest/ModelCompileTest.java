// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.modeltest;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** What the typed members refuse at compile time (spec sdk-model.md 7): a wrong type and an unknown field. */
class ModelCompileTest {
    @TempDir
    Path out;

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "0 | tx.check(a, Account_.TITLE.eq(\"x\")); tx.increment(a, Account_.MOVES, 1L);",
                "0 | tx.increment(a, Account_.BALANCE, Money.of(\"1\")); tx.set(a, Account_.TITLE, \"t\");",
                "1 | tx.set(a, Account_.NOPE, \"x\");",
                "1 | tx.check(a, Account_.TITLE.eq(1));",
                "1 | tx.set(a, Account_.MOVES, \"one\");",
                "1 | tx.increment(a, Account_.TITLE, \"x\");",
                "1 | tx.increment(a, Account_.BALANCE, java.math.BigDecimal.ONE);",
                "1 | tx.check(a, Person_.RANK.ge(1));",
                "1 | tx.set(a, Person_.CITY, \"Kyiv\");",
                "1 | Person p = tx.get(a);",
                "1 | tx.get(a, Person_.CITY);",
                "1 | db.repository(Person.class).findBy(Person_.EMAIL, 7);",
                "1 | db.repository(Person.class).list().where(Account_.TITLE.eq(\"x\"));",
            })
    void aStatement(int errors, String statement) {
        String source = """
                package com.oliviadb.client.modeltest;
                import com.oliviadb.client.model.*;
                class Snippet {
                    void run(EntityDb db, Tx tx, Address<Account> a) {
                        %s
                    }
                }
                """.formatted(statement);
        var file = new SimpleJavaFileObject(URI.create("string:///Snippet.java"), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignore) {
                return source;
            }
        };
        var said = new DiagnosticCollector<JavaFileObject>();
        boolean compiled = ToolProvider.getSystemJavaCompiler()
                .getTask(
                        null,
                        null,
                        said,
                        List.of(
                                "-proc:none",
                                "-d",
                                out.toString(),
                                "-classpath",
                                System.getProperty("java.class.path")),
                        null,
                        List.of(file))
                .call();
        assertEquals(errors == 0, compiled, () -> statement + ": " + said.getDiagnostics());
    }
}
