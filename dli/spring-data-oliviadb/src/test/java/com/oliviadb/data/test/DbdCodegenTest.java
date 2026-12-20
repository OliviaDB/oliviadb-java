// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.data.test;

import static org.junit.jupiter.api.Assertions.*;

import com.oliviadb.data.Child;
import com.oliviadb.data.mapping.OliviaDbMappingContext;
import com.oliviadb.data.repository.OliviaDbRepository;
import com.oliviadb.dli.Runtime;
import java.lang.reflect.ParameterizedType;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;

/**
 * The Java that {@code oliviadb codegen java --target spring-boot-4} wrote (and {@code --target
 * spring-boot-3}: the same text; the Boot 3 build of this module, spring-data-oliviadb-boot3, runs this test on Spring Boot 3.5) from the DBD, PSB and
 * copybooks of the core repository's codegen test compiles against this module: the root's
 * record has a {@code @Child} list for each dependent segment, its repository is an
 * {@code OliviaDbRepository} keyed by the type of the DBD's sequence field, and the mapping
 * context accepts the aggregate with the layout of the copybook (fields at their places).
 */
class DbdCodegenTest {
    @Test
    void generatedAggregateAndRepositoryCompileAndMap() throws Exception {
        Path src = Path.of(getClass().getResource("/codegen-dli/spring-boot-4").toURI());
        Path out = Files.createTempDirectory("oliviadb-dbdgen-spring");
        List<String> args =
                new ArrayList<>(List.of("-d", out.toString(), "-cp", System.getProperty("java.class.path")));
        // The checked-in files are *.java.txt: the build's formatters do not apply to generated text.
        try (Stream<Path> w = Files.walk(src)) {
            for (Path p : w.filter(p -> p.toString().endsWith(".java.txt")).toList()) {
                Path to =
                        out.resolve("src").resolve(src.relativize(p).toString().replaceAll("\\.txt$", ""));
                Files.createDirectories(to.getParent());
                Files.copy(p, to);
                args.add(to.toString());
            }
        }
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, args.toArray(new String[0])));
        try (URLClassLoader cl = new URLClassLoader(
                new java.net.URL[] {out.toUri().toURL()}, getClass().getClassLoader())) {
            Class<?> sum = cl.loadClass("com.example.auth.authdb.Autsum");
            Class<?> repo = cl.loadClass("com.example.auth.authdb.AutsumRepository");
            ParameterizedType sup = (ParameterizedType) repo.getGenericInterfaces()[0];
            assertEquals(OliviaDbRepository.class, sup.getRawType());
            assertEquals(sum, sup.getActualTypeArguments()[0]);
            assertEquals(Long.class, sup.getActualTypeArguments()[1], "ACCTID is a packed key of 11 digits");
            assertTrue(
                    sum.getRecordComponents()[sum.getRecordComponents().length - 1].isAnnotationPresent(Child.class));
            String json = new OliviaDbMappingContext()
                    .getRequiredPersistentEntity(sum)
                    .layout(Runtime.EBCDIC)
                    .canonicalJson();
            assertTrue(
                    json.contains(
                            "{\"encoding\":\"packed\",\"length\":6,\"name\":\"SUM-ACCT-ID\",\"number\":1,\"offset\":0,\"scale\":0,\"signed\":true}"),
                    json);
            assertTrue(json.contains("\"name\":\"SUM-LIMIT\""), json);
            assertTrue(json.contains("\"dbd\":\"AUTHDB\""), json);
        }
    }
}
