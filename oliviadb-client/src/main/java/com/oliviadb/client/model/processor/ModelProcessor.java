// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client.model.processor;

import com.oliviadb.client.schema.ChildCollection;
import com.oliviadb.client.schema.Condition;
import com.oliviadb.client.schema.Discriminator;
import com.oliviadb.client.schema.EntityVersion;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.Writer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.annotation.processing.SupportedAnnotationTypes;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.tools.Diagnostic;
import javax.tools.StandardLocation;

/**
 * Writes the metamodel of each {@code @Aggregate}, {@code @Child} and {@code @Projection} class: for {@code Customer}
 * the class {@code Customer_} in its package, with a typed constant for each field, child collection and declared
 * condition. A nested class {@code Shop.Order} gives {@code Shop_Order_}.
 */
@SupportedAnnotationTypes({
    "com.oliviadb.client.schema.Aggregate",
    "com.oliviadb.client.schema.Child",
    "com.oliviadb.client.schema.Projection",
    "com.oliviadb.client.schema.Case",
    "com.oliviadb.client.schema.Cases",
    "com.oliviadb.client.schema.UnknownCase"
})
public final class ModelProcessor extends AbstractProcessor {
    private static final String MODEL = "com.oliviadb.client.model.";

    /** For the compiler's service loader. */
    public ModelProcessor() {}

    @Override
    public SourceVersion getSupportedSourceVersion() {
        return SourceVersion.latestSupported();
    }

    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment round) {
        Set<TypeElement> types = new java.util.LinkedHashSet<>();
        for (TypeElement annotation : annotations) {
            for (Element e : round.getElementsAnnotatedWith(annotation)) {
                if (e instanceof TypeElement type) {
                    types.add(type);
                }
            }
        }
        for (TypeElement type : types) {
            write(type);
            nativeImage(type);
        }
        return false;
    }

    private void write(TypeElement type) {
        String pkg = processingEnv
                .getElementUtils()
                .getPackageOf(type)
                .getQualifiedName()
                .toString();
        StringBuilder name = new StringBuilder(type.getSimpleName() + "_");
        boolean visible = type.getModifiers().contains(Modifier.PUBLIC);
        for (Element up = type.getEnclosingElement(); up instanceof TypeElement t; up = up.getEnclosingElement()) {
            name.insert(0, t.getSimpleName() + "_");
            visible &= t.getModifiers().contains(Modifier.PUBLIC);
            if (type.getModifiers().contains(Modifier.PRIVATE)) {
                error("a private class has no metamodel", type);
                return;
            }
        }
        String owner = type.getQualifiedName().toString();
        Map<String, String> constants = new LinkedHashMap<>();
        for (VariableElement f : members(type)) {
            if (f.getAnnotation(EntityVersion.class) != null || f.getAnnotation(Discriminator.class) != null) {
                continue;
            }
            String member = f.getSimpleName().toString();
            TypeMirror t = f.asType();
            if (erasure(t).equals("java.util.Optional")) {
                t = ((DeclaredType) t).getTypeArguments().get(0);
            }
            String value = text(t);
            String kind = f.getAnnotation(ChildCollection.class) == null && numeric(t) ? "NumericField" : "Field";
            add(
                    constants,
                    constant(member),
                    MODEL + kind + "<" + owner + ", " + value + "> " + constant(member) + " = " + MODEL + kind + ".of("
                            + owner + ".class, \"" + member + "\")",
                    type);
        }
        for (Condition c : type.getAnnotationsByType(Condition.class)) {
            add(
                    constants,
                    constant(c.name()),
                    MODEL + "Condition<" + owner + "> " + constant(c.name()) + " = " + MODEL + "Condition.declared("
                            + owner + ".class, \"" + c.name() + "\")",
                    type);
        }
        String qualified = pkg.isEmpty() ? name.toString() : pkg + "." + name;
        try (PrintWriter out = new PrintWriter(
                processingEnv.getFiler().createSourceFile(qualified, type).openWriter())) {
            if (!pkg.isEmpty()) {
                out.println("package " + pkg + ";");
                out.println();
            }
            out.println("/** The metamodel of {@code " + type.getSimpleName() + "}. */");
            out.println((visible ? "public " : "") + "final class " + name + " {");
            out.println("    private " + name + "() {}");
            for (String c : constants.values()) {
                out.println();
                out.println("    public static final " + c + ";");
            }
            out.println("}");
        } catch (IOException e) {
            error("cannot write " + qualified + ": " + e.getMessage(), type);
        }
    }

    /**
     * The model is read by reflection: the reachability metadata of GraalVM for the class and for the value types, enums,
     * superclasses and exceptions it names, where {@code native-image} looks for it.
     */
    private void nativeImage(TypeElement type) {
        Set<String> named = new TreeSet<>();
        reach(type, named);
        String owner = processingEnv.getElementUtils().getBinaryName(type).toString();
        String at = "META-INF/native-image/oliviadb-model/" + owner + "/reflect-config.json";
        try (Writer out = processingEnv
                .getFiler()
                .createResource(StandardLocation.CLASS_OUTPUT, "", at, type)
                .openWriter()) {
            out.write(named.stream()
                    .map(n -> "  {\"name\": \"" + n
                            + "\", \"allDeclaredFields\": true, \"allDeclaredConstructors\": true,"
                            + " \"allDeclaredMethods\": true}")
                    .collect(Collectors.joining(",\n", "[\n", "\n]\n")));
        } catch (IOException e) {
            error("cannot write " + at + ": " + e.getMessage(), type);
        }
    }

    private void reach(TypeElement type, Set<String> named) {
        String name = processingEnv.getElementUtils().getBinaryName(type).toString();
        // The JDK's and the SDK's own classes are not the application's.
        if (name.startsWith("java.")
                || name.startsWith("javax.")
                || name.startsWith("com.oliviadb.client.model.")
                || name.startsWith("com.oliviadb.client.schema.")
                || !named.add(name)) {
            return;
        }
        reach(type.getSuperclass(), named);
        marks(type, named);
        type.getPermittedSubclasses().forEach(c -> reach(c, named));
        for (Element member : type.getEnclosedElements()) {
            if (member instanceof VariableElement f && !f.getModifiers().contains(Modifier.STATIC)) {
                reach(f.asType(), named);
                marks(f, named);
            }
        }
    }

    private void reach(TypeMirror t, Set<String> named) {
        if (t instanceof DeclaredType d && d.asElement() instanceof TypeElement e) {
            reach(e, named);
            d.getTypeArguments().forEach(a -> reach(a, named));
        }
    }

    /** The classes the marks of an element name: a declared exception, a child's parent. */
    private void marks(Element at, Set<String> named) {
        at.getAnnotationMirrors().forEach(m -> m.getElementValues().values().forEach(v -> value(v.getValue(), named)));
    }

    private void value(Object v, Set<String> named) {
        if (v instanceof TypeMirror t) {
            reach(t, named);
        } else if (v instanceof AnnotationMirror m) {
            m.getElementValues().values().forEach(x -> value(x.getValue(), named));
        } else if (v instanceof List<?> list) {
            list.forEach(x -> value(((AnnotationValue) x).getValue(), named));
        }
    }

    private void add(Map<String, String> constants, String name, String declaration, TypeElement type) {
        if (constants.put(name, declaration) != null) {
            error("two members give the constant " + name, type);
        }
    }

    private void error(String message, Element at) {
        processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, message, at);
    }

    /**
     * The members the class names: of a sealed interface with cases, the fields of its first case that it declares as
     * methods.
     */
    private List<VariableElement> members(TypeElement type) {
        if (type.getKind() != ElementKind.INTERFACE
                || type.getPermittedSubclasses().isEmpty()) {
            return fields(type);
        }
        Set<String> declared = new TreeSet<>();
        for (Element e : processingEnv.getElementUtils().getAllMembers(type)) {
            if (e.getKind() == ElementKind.METHOD && !e.getModifiers().contains(Modifier.STATIC)) {
                declared.add(e.getSimpleName().toString());
            }
        }
        TypeElement first =
                (TypeElement) ((DeclaredType) type.getPermittedSubclasses().get(0)).asElement();
        return fields(first).stream()
                .filter(f -> declared.contains(f.getSimpleName().toString()))
                .toList();
    }

    /** The instance fields, the inherited ones first. */
    private List<VariableElement> fields(TypeElement type) {
        List<VariableElement> out = new ArrayList<>();
        TypeMirror up = type.getSuperclass();
        if (up.getKind() == TypeKind.DECLARED && ((DeclaredType) up).asElement() instanceof TypeElement s) {
            out.addAll(fields(s));
        }
        for (Element e : type.getEnclosedElements()) {
            if (e.getKind() == ElementKind.FIELD && !e.getModifiers().contains(Modifier.STATIC)) {
                out.add((VariableElement) e);
            }
        }
        return out;
    }

    private String erasure(TypeMirror t) {
        return processingEnv.getTypeUtils().erasure(t).toString().replaceAll("@\\S+ ", "");
    }

    /** The type as source text, without its type annotations. */
    private String text(TypeMirror t) {
        if (t.getKind().isPrimitive()) {
            return processingEnv
                    .getTypeUtils()
                    .boxedClass(processingEnv.getTypeUtils().getPrimitiveType(t.getKind()))
                    .getQualifiedName()
                    .toString();
        }
        if (t.getKind() == TypeKind.ARRAY) {
            return text(((javax.lang.model.type.ArrayType) t).getComponentType()) + "[]";
        }
        if (t instanceof DeclaredType d && d.asElement() instanceof TypeElement e) {
            String base = e.getQualifiedName().toString();
            if (d.getTypeArguments().isEmpty()) {
                return base;
            }
            return base + "<"
                    + String.join(
                            ", ", d.getTypeArguments().stream().map(this::text).toList()) + ">";
        }
        return t.toString();
    }

    /** What the server can add to: an integer, a decimal, or a value type of one. */
    private boolean numeric(TypeMirror t) {
        switch (t.getKind()) {
            case BYTE, SHORT, INT, LONG:
                return true;
            case DECLARED:
                break;
            default:
                return false;
        }
        TypeElement e = (TypeElement) ((DeclaredType) t).asElement();
        if (e.getKind() == ElementKind.RECORD && e.getRecordComponents().size() == 1) {
            return numeric(e.getRecordComponents().get(0).asType());
        }
        return switch (e.getQualifiedName().toString()) {
            case "java.lang.Byte",
                    "java.lang.Short",
                    "java.lang.Integer",
                    "java.lang.Long",
                    "java.math.BigInteger",
                    "java.math.BigDecimal" -> true;
            default -> false;
        };
    }

    private static String constant(String member) {
        return member.replaceAll("([a-z0-9])([A-Z])", "$1_$2")
                .replaceAll("([A-Z]+)([A-Z][a-z])", "$1_$2")
                .toUpperCase(Locale.ROOT);
    }
}
