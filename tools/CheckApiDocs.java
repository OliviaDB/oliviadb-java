// SPDX-License-Identifier: Apache-2.0
import com.sun.source.doctree.BlockTagTree;
import com.sun.source.doctree.DocCommentTree;
import com.sun.source.doctree.DocTree;
import com.sun.source.doctree.SnippetTree;
import com.sun.source.doctree.UnknownBlockTagTree;
import com.sun.source.tree.AnnotationTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.LineMap;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.ModifiersTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.DocTrees;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.lang.model.element.Modifier;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

/**
 * Check that every public Java API declaration has a Javadoc description (or {@code @hidden}),
 * and optionally compile Javadoc code examples with {@code javac}.
 *
 * <p>Uses the JDK's own {@link JavacTask} parser and {@link DocTrees} API.
 *
 * <p>Usage:
 * <pre>
 *   java tools/CheckApiDocs.java [--root DIR] [--stats] [--compile-examples CLASSPATH]
 * </pre>
 */
public final class CheckApiDocs {
    private static final Pattern PRE_CODE =
            Pattern.compile("<pre>\\s*\\{@code\\s*(.*?)\\s*\\}\\s*</pre>", Pattern.DOTALL);

    private record Example(String file, long line, String code) {}

    private static final class Stats {
        int total;
        int described;
        final List<String> hidden = new ArrayList<>();
        final List<String> missing = new ArrayList<>();
        final List<Example> examples = new ArrayList<>();
    }

    private CheckApiDocs() {}

    public static void main(String[] args) throws Exception {
        Path root = Path.of(".").toAbsolutePath().normalize();
        boolean showStats = false;
        String compileClasspath = null;
        boolean listHidden = false;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--root" -> root = Path.of(args[++i]).toAbsolutePath().normalize();
                case "--stats" -> showStats = true;
                case "--list-hidden" -> listHidden = true;
                case "--compile-examples" -> compileClasspath = args[++i];
                default -> {
                    System.err.println("Unknown option: " + args[i]);
                    System.exit(2);
                }
            }
        }

        List<Path> files = discoverSources(root);
        Stats stats = checkSources(root, files);

        for (String m : stats.missing) {
            System.out.println("missing javadoc: " + m);
        }
        if (listHidden) {
            for (String h : stats.hidden) {
                System.out.println("hidden: " + h);
            }
        }

        List<String> exampleErrors = new ArrayList<>();
        if (compileClasspath != null && !stats.examples.isEmpty()) {
            exampleErrors.addAll(compileExamples(stats.examples, compileClasspath));
            for (String e : exampleErrors) {
                System.out.println("example error: " + e);
            }
        }

        if (showStats || !stats.missing.isEmpty() || !exampleErrors.isEmpty()) {
            System.out.printf(
                    "check_api_docs: %d public names, %d described, %d hidden, %d missing, %d examples, %d example errors%n",
                    stats.total,
                    stats.described,
                    stats.hidden.size(),
                    stats.missing.size(),
                    stats.examples.size(),
                    exampleErrors.size());
        }
        if (!stats.missing.isEmpty() || !exampleErrors.isEmpty()) {
            System.exit(1);
        }
    }

    private static List<Path> discoverSources(Path root) throws IOException {
        List<Path> mainFiles = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(root)) {
            walk.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> {
                        String rel = root.relativize(p).toString().replace('\\', '/');
                        if (rel.contains("/target/") || rel.startsWith("target/")) return false;
                        if (rel.startsWith("examples/") || rel.startsWith("dli/oliviadb-sql-jdbc-test/")) return false;
                        if (rel.endsWith("module-info.java") || rel.endsWith("package-info.java")) return false;
                        return rel.contains("/src/main/java/") || rel.startsWith("src/main/java/");
                    })
                    .sorted(Comparator.naturalOrder())
                    .forEach(mainFiles::add);
        }
        if (!mainFiles.isEmpty()) {
            return mainFiles;
        }
        // Fallback for synthetic test directories.
        List<Path> fallback = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(root)) {
            walk.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !p.getFileName().toString().equals("module-info.java"))
                    .sorted(Comparator.naturalOrder())
                    .forEach(fallback::add);
        }
        return fallback;
    }

    private static Stats checkSources(Path root, List<Path> files) throws IOException {
        Stats stats = new Stats();
        if (files.isEmpty()) {
            return stats;
        }
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("No system Java compiler available (run on JDK 21)");
        }
        try (StandardJavaFileManager fm = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
            Iterable<? extends JavaFileObject> units = fm.getJavaFileObjectsFromPaths(files);
            JavacTask task = (JavacTask) compiler.getTask(
                    new PrintWriter(new StringWriter()), fm, null, List.of("--release", "21"), null, units);
            DocTrees docTrees = DocTrees.instance(task);
            Iterable<? extends CompilationUnitTree> parsed = task.parse();
            for (CompilationUnitTree cu : parsed) {
                Path filePath = Path.of(cu.getSourceFile().toUri()).toAbsolutePath().normalize();
                String rel = root.relativize(filePath).toString().replace('\\', '/');
                LineMap lineMap = cu.getLineMap();
                String rawSource = Files.readString(filePath, StandardCharsets.UTF_8);
                extractRawExamples(rel, rawSource, stats.examples);
                new ApiScanner(docTrees, cu, rel, lineMap, stats).scan(cu, null);
            }
        }
        return stats;
    }

    private static void extractRawExamples(String rel, String src, List<Example> out) {
        // Extract explicit `@snippet` or fenced `<pre>{@code ...}</pre>` blocks marked with `// example`
        // or inside Javadoc that carry imports/runnable snippets.
        Matcher m = PRE_CODE.matcher(src);
        while (m.find()) {
            String code = m.group(1);
            // Strip leading Javadoc ` * ` prefixes on every line.
            String[] lines = code.split("\n", -1);
            StringBuilder clean = new StringBuilder();
            for (String line : lines) {
                clean.append(line.replaceFirst("^\\s*\\* ?", "")).append('\n');
            }
            String cleaned = clean.toString().trim();
            if (cleaned.startsWith("// example") || cleaned.contains("import com.oliviadb.")) {
                long lineNo = src.substring(0, m.start()).chars().filter(c -> c == '\n').count() + 1;
                out.add(new Example(rel, lineNo, cleaned));
            }
        }
    }

    private static boolean hasHiddenTag(DocCommentTree doc) {
        if (doc == null) return false;
        for (DocTree tag : doc.getBlockTags()) {
            if (tag instanceof UnknownBlockTagTree u && "hidden".equals(u.getTagName())) {
                return true;
            }
            if (tag instanceof BlockTagTree b && "hidden".equals(b.getTagName())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasDescription(DocCommentTree doc) {
        if (doc == null) return false;
        StringBuilder sb = new StringBuilder();
        for (DocTree t : doc.getFullBody()) {
            sb.append(t.toString());
        }
        if (!sb.toString().trim().isEmpty()) {
            return true;
        }
        // Accept `@inheritDoc` or a non-empty `@return` / `@param` if body is solely inheritDoc.
        return doc.toString().contains("{@inheritDoc}");
    }

    private static boolean hasAnnotation(ModifiersTree mods, String simpleName) {
        for (AnnotationTree ann : mods.getAnnotations()) {
            String name = ann.getAnnotationType().toString();
            if (name.equals(simpleName) || name.endsWith("." + simpleName)) {
                return true;
            }
        }
        return false;
    }

    private static final class ApiScanner extends TreePathScanner<Void, Void> {
        private final DocTrees docTrees;
        private final CompilationUnitTree cu;
        private final String rel;
        private final LineMap lineMap;
        private final Stats stats;
        private final Deque<ClassTree> enclosingTypes = new ArrayDeque<>();
        private final Deque<String> enclosingNames = new ArrayDeque<>();

        ApiScanner(DocTrees docTrees, CompilationUnitTree cu, String rel, LineMap lineMap, Stats stats) {
            this.docTrees = docTrees;
            this.cu = cu;
            this.rel = rel;
            this.lineMap = lineMap;
            this.stats = stats;
        }

        private boolean parentIsInterfaceLike() {
            ClassTree parent = enclosingTypes.peek();
            if (parent == null) return false;
            Tree.Kind k = parent.getKind();
            return k == Tree.Kind.INTERFACE || k == Tree.Kind.ANNOTATION_TYPE;
        }

        private boolean isPublicMember(ModifiersTree mods) {
            if (mods.getFlags().contains(Modifier.PRIVATE)) return false;
            if (mods.getFlags().contains(Modifier.PUBLIC)) return true;
            return parentIsInterfaceLike() && !mods.getFlags().contains(Modifier.PROTECTED);
        }

        private String qualName(String simple) {
            if (enclosingNames.isEmpty()) return simple;
            List<String> parts = new ArrayList<>(enclosingNames);
            java.util.Collections.reverse(parts);
            parts.add(simple);
            return String.join(".", parts);
        }

        private long lineOf(Tree node) {
            long pos = docTrees.getSourcePositions().getStartPosition(cu, node);
            return pos >= 0 ? lineMap.getLineNumber(pos) : 1;
        }

        private void recordSnippets(DocCommentTree doc, Tree node) {
            if (doc == null) return;
            for (DocTree t : doc.getFullBody()) {
                if (t instanceof SnippetTree st && st.getBody() != null) {
                    String body = st.getBody().getBody();
                    if (body != null && !body.trim().isEmpty()) {
                        stats.examples.add(new Example(rel, lineOf(node), body.trim()));
                    }
                }
            }
        }

        @Override
        public Void visitClass(ClassTree node, Void p) {
            if (node.getSimpleName().isEmpty()) {
                return null; // anonymous class
            }
            boolean isPublic = enclosingTypes.isEmpty()
                    ? node.getModifiers().getFlags().contains(Modifier.PUBLIC)
                    : isPublicMember(node.getModifiers());
            if (!isPublic) {
                return null;
            }
            String name = qualName(node.getSimpleName().toString());
            DocCommentTree doc = docTrees.getDocCommentTree(getCurrentPath());
            stats.total++;
            if (hasHiddenTag(doc)) {
                stats.hidden.add(rel + ": " + name);
                return null; // whole type hidden from reference
            }
            if (!hasDescription(doc)) {
                stats.missing.add(rel + ":" + lineOf(node) + ": " + name);
            } else {
                stats.described++;
                recordSnippets(doc, node);
            }
            enclosingTypes.push(node);
            enclosingNames.push(node.getSimpleName().toString());
            try {
                for (Tree member : node.getMembers()) {
                    scan(member, null);
                }
            } finally {
                enclosingTypes.pop();
                enclosingNames.pop();
            }
            return null;
        }

        @Override
        public Void visitMethod(MethodTree node, Void p) {
            if (enclosingTypes.isEmpty()) return null;
            if (!isPublicMember(node.getModifiers())) return null;
            if (hasAnnotation(node.getModifiers(), "Override")) return null;
            // Skip compact record constructors if implicit? No, explicit constructors in source are checked.
            String mname = node.getName().contentEquals("<init>")
                    ? enclosingTypes.peek().getSimpleName().toString()
                    : node.getName().toString();
            // Skip standard Object overrides even if @Override was omitted? Checkstyle requires @Override anyway.
            String name = qualName(mname);
            DocCommentTree doc = docTrees.getDocCommentTree(getCurrentPath());
            stats.total++;
            if (hasHiddenTag(doc)) {
                stats.hidden.add(rel + ": " + name);
                return null;
            }
            if (!hasDescription(doc)) {
                stats.missing.add(rel + ":" + lineOf(node) + ": " + name);
            } else {
                stats.described++;
                recordSnippets(doc, node);
            }
            return null;
        }

        @Override
        public Void visitVariable(VariableTree node, Void p) {
            if (enclosingTypes.isEmpty()) return null;
            // Only direct fields / enum constants of a class (we only scan class members directly).
            ClassTree parent = enclosingTypes.peek();
            boolean isEnumConst = parent.getKind() == Tree.Kind.ENUM
                    && node.getModifiers().getFlags().isEmpty()
                    && node.getType() != null
                    && node.getType().toString().equals(parent.getSimpleName().toString());
            // In JavacTask.parse(), enum constants have kind VARIABLE with PUBLIC STATIC FINAL flags or empty flags.
            boolean isPublic = isPublicMember(node.getModifiers()) || isEnumConst;
            if (!isPublic) return null;
            String name = qualName(node.getName().toString());
            DocCommentTree doc = docTrees.getDocCommentTree(getCurrentPath());
            stats.total++;
            if (hasHiddenTag(doc)) {
                stats.hidden.add(rel + ": " + name);
                return null;
            }
            if (!hasDescription(doc)) {
                stats.missing.add(rel + ":" + lineOf(node) + ": " + name);
            } else {
                stats.described++;
            }
            return null;
        }
    }

    private static List<String> compileExamples(List<Example> examples, String classpath) throws IOException {
        List<String> errors = new ArrayList<>();
        Path tmp = Files.createTempDirectory("oliviadb-javadoc-examples-");
        try {
            List<Path> sources = new ArrayList<>();
            List<Example> index = new ArrayList<>();
            for (int i = 0; i < examples.size(); i++) {
                Example ex = examples.get(i);
                String clsName = "Example_" + i;
                String wrapped = wrapSnippet(clsName, ex.code());
                Path src = tmp.resolve(clsName + ".java");
                Files.writeString(src, wrapped, StandardCharsets.UTF_8);
                sources.add(src);
                index.add(ex);
            }
            JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
            DiagnosticCollector<JavaFileObject> diags = new DiagnosticCollector<>();
            try (StandardJavaFileManager fm = compiler.getStandardFileManager(diags, null, StandardCharsets.UTF_8)) {
                List<String> opts = new ArrayList<>(List.of("--release", "21", "-d", tmp.toString()));
                if (!classpath.isEmpty()) {
                    opts.add("-cp");
                    opts.add(classpath);
                }
                JavaCompiler.CompilationTask task =
                        compiler.getTask(null, fm, diags, opts, null, fm.getJavaFileObjectsFromPaths(sources));
                if (!task.call()) {
                    for (Diagnostic<? extends JavaFileObject> d : diags.getDiagnostics()) {
                        if (d.getKind() != Diagnostic.Kind.ERROR) continue;
                        String srcName = d.getSource() != null ? d.getSource().getName() : "";
                        String where = srcName;
                        for (int i = 0; i < sources.size(); i++) {
                            if (srcName.endsWith("Example_" + i + ".java")) {
                                Example ex = index.get(i);
                                where = ex.file() + ":" + ex.line();
                                break;
                            }
                        }
                        errors.add(where + ": " + d.getMessage(null));
                    }
                }
            }
        } finally {
            try (Stream<Path> walk = Files.walk(tmp)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                    }
                });
            }
        }
        return errors;
    }

    private static String wrapSnippet(String clsName, String code) {
        StringBuilder imports = new StringBuilder();
        StringBuilder body = new StringBuilder();
        for (String line : code.split("\n")) {
            String t = line.trim();
            if (t.startsWith("import ")) {
                imports.append(line).append('\n');
            } else {
                body.append("        ").append(line).append('\n');
            }
        }
        return imports
                + "public final class " + clsName + " {\n"
                + "    public static void run() throws Exception {\n"
                + body
                + "    }\n"
                + "}\n";
    }
}
