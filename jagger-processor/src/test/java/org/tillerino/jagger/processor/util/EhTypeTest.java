package org.tillerino.jagger.processor.util;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.source.util.JavacTask;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.annotation.processing.Filer;
import javax.annotation.processing.Messager;
import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.TypeVariable;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.tillerino.jagger.processor.JaggerContext;
import org.tillerino.jagger.processor.util.EhType.DeclaredEhType;
import org.tillerino.jagger.processor.util.EhType.TypeVar;

class EhTypeTest {
    @Test
    void typeVariableIsHandled() throws IOException {
        JaggerContext ctx = contextFor("""
                package test;

                class Box<T> {}
                """);
        TypeElement box = ctx.elements.getTypeElement("test.Box");
        TypeVariable t = (TypeVariable) box.getTypeParameters().get(0).asType();

        assertThat(EhType.from(t, ctx)).isInstanceOf(TypeVar.class);

        TypeMirror string = string(ctx);
        DeclaredType boxOfT = ctx.types.getDeclaredType(box, t);
        EhType bound = EhType.from(boxOfT, ctx).applyTypeBindings(Map.of(TypeVar.of(t, ctx), EhType.from(string, ctx)));

        assertThat(ctx.types.isSameType(bound.typeMirror(), ctx.types.getDeclaredType(box, string)))
                .isTrue();
    }

    @Test
    void memberTypeKeepsEnclosingType() throws IOException {
        JaggerContext ctx = contextFor("""
                package test;

                class Outer<T> {
                    class Inner<U> {}
                }
                """);
        TypeElement outer = ctx.elements.getTypeElement("test.Outer");
        TypeElement inner = ctx.elements.getTypeElement("test.Outer.Inner");
        TypeVariable tOuter = (TypeVariable) outer.getTypeParameters().get(0).asType();
        TypeVariable uInner = (TypeVariable) inner.getTypeParameters().get(0).asType();

        TypeMirror string = string(ctx);
        TypeMirror integer = integer(ctx);

        DeclaredType outerOfT = ctx.types.getDeclaredType(outer, tOuter);
        DeclaredType innerOfTU = ctx.types.getDeclaredType(outerOfT, inner, uInner);

        EhType bound = EhType.from(innerOfTU, ctx)
                .applyTypeBindings(Map.of(
                        TypeVar.of(tOuter, ctx),
                        EhType.from(string, ctx),
                        TypeVar.of(uInner, ctx),
                        EhType.from(integer, ctx)));

        DeclaredType expected = ctx.types.getDeclaredType(ctx.types.getDeclaredType(outer, string), inner, integer);

        assertThat(ctx.types.isSameType(bound.typeMirror(), expected)).isTrue();
    }

    @Test
    void memberTypeEqualityIncludesEnclosingType() throws IOException {
        JaggerContext ctx = contextFor("""
                package test;

                class Outer<T> {
                    class Inner<U> {}
                }
                """);
        TypeElement outer = ctx.elements.getTypeElement("test.Outer");
        TypeElement inner = ctx.elements.getTypeElement("test.Outer.Inner");
        TypeMirror string = string(ctx);
        TypeMirror integer = integer(ctx);

        DeclaredType outerString = ctx.types.getDeclaredType(outer, string);
        DeclaredType outerInteger = ctx.types.getDeclaredType(outer, integer);

        EhType stringInner = EhType.from(ctx.types.getDeclaredType(outerString, inner, integer), ctx);
        EhType integerInner = EhType.from(ctx.types.getDeclaredType(outerInteger, inner, integer), ctx);

        assertThat(stringInner).isNotEqualTo(integerInner);
    }

    @Test
    void superTypesContainDeclaredSupertypes() throws IOException {
        JaggerContext ctx = contextFor("""
                package test;

                class Parent<T> {}

                class Child extends Parent<String> implements Runnable {
                    public void run() {}
                }
                """);
        EhType child = EhType.from(ctx.elements.getTypeElement("test.Child").asType(), ctx);
        TypeElement parent = ctx.elements.getTypeElement("test.Parent");
        DeclaredType expectedParent = ctx.types.getDeclaredType(parent, string(ctx));

        List<DeclaredEhType> superTypes = ((DeclaredEhType) child).superTypes();

        assertThat(superTypes).hasSize(2);
        assertThat(superTypes)
                .extracting(EhType::typeMirror)
                .anySatisfy(type ->
                        assertThat(ctx.types.isSameType(type, expectedParent)).isTrue())
                .anySatisfy(type -> assertThat(type.toString()).isEqualTo("java.lang.Runnable"));
    }

    @Test
    void superTypesExcludeObject() throws IOException {
        JaggerContext ctx = contextFor("""
                package test;

                class Root {}
                """);
        EhType root = EhType.from(ctx.elements.getTypeElement("test.Root").asType(), ctx);

        assertThat(((DeclaredEhType) root).superTypes()).isEmpty();
    }

    @Test
    void superTypesExcludeAnnotatedObject() throws IOException {
        JaggerContext ctx = contextFor("""
                package test;

                import java.lang.annotation.ElementType;
                import java.lang.annotation.Target;

                @Target(ElementType.TYPE_USE)
                @interface TypeUse {}

                class AnnotatedRoot extends @TypeUse Object {}
                """);
        EhType root =
                EhType.from(ctx.elements.getTypeElement("test.AnnotatedRoot").asType(), ctx);

        assertThat(((DeclaredEhType) root).superTypes()).isEmpty();
    }

    @Test
    void equalBindingDoesNotRebuild() throws IOException {
        JaggerContext ctx = contextFor("""
                package test;

                class Box<T> {}
                """);
        TypeElement box = ctx.elements.getTypeElement("test.Box");
        TypeVariable t = (TypeVariable) box.getTypeParameters().get(0).asType();
        EhType boxOfT = EhType.from(ctx.types.getDeclaredType(box, t), ctx);
        TypeVar typeVar = TypeVar.of(t, ctx);

        assertThat(boxOfT.applyTypeBindings(Map.of(typeVar, typeVar))).isSameAs(boxOfT);
    }

    @Test
    void plainNameMatchesPlainTypeName() throws IOException {
        JaggerContext ctx = contextFor("""
                package test;

                class Box<T> {}
                """);
        TypeElement box = ctx.elements.getTypeElement("test.Box");
        TypeElement list = ctx.elements.getTypeElement("java.util.List");
        TypeElement map = ctx.elements.getTypeElement("java.util.Map");
        TypeMirror string = string(ctx);
        TypeMirror intType = ctx.types.getPrimitiveType(TypeKind.INT);
        TypeMirror intArray = ctx.types.getArrayType(intType);
        TypeMirror boxOfString = ctx.types.getDeclaredType(box, string);

        record Case(TypeMirror type, String expectedName) {}
        List<Case> cases = List.of(
                new Case(intType, "PrimitiveInt"),
                new Case(intArray, "ArrayOfPrimitiveInt"),
                new Case(ctx.types.getArrayType(intArray), "ArrayOfArrayOfPrimitiveInt"),
                new Case(string, "String"),
                new Case(boxOfString, "BoxOfString"),
                new Case(ctx.types.getDeclaredType(map, string, intArray), "MapOfStringAndArrayOfPrimitiveInt"),
                new Case(ctx.types.getDeclaredType(list, boxOfString), "ListOfBoxOfString"));

        for (Case c : cases) {
            assertThat(EhType.from(c.type(), ctx).plainName()).isEqualTo(c.expectedName());
        }
    }

    private static TypeMirror string(JaggerContext ctx) {
        return ctx.elements.getTypeElement(String.class.getName()).asType();
    }

    private static TypeMirror integer(JaggerContext ctx) {
        return ctx.elements.getTypeElement(Integer.class.getName()).asType();
    }

    private static JaggerContext contextFor(String source) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        StandardJavaFileManager fileManager =
                compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8);

        JavaFileObject sourceFile =
                new SimpleJavaFileObject(URI.create("string:///test/Source.java"), JavaFileObject.Kind.SOURCE) {
                    @Override
                    public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                        return source;
                    }
                };

        JavacTask task = (JavacTask)
                compiler.getTask(null, fileManager, diagnostics, List.of("-proc:none"), null, List.of(sourceFile));
        task.parse();
        task.analyze();

        assertThat(diagnostics.getDiagnostics()).noneMatch(diagnostic -> diagnostic.getKind() == Diagnostic.Kind.ERROR);

        ProcessingEnvironment env = new ProcessingEnvironment() {
            @Override
            public Map<String, String> getOptions() {
                return Map.of();
            }

            @Override
            public Messager getMessager() {
                return NOOP_MESSAGER;
            }

            @Override
            public Filer getFiler() {
                return null;
            }

            @Override
            public Elements getElementUtils() {
                return task.getElements();
            }

            @Override
            public Types getTypeUtils() {
                return task.getTypes();
            }

            @Override
            public SourceVersion getSourceVersion() {
                return SourceVersion.latestSupported();
            }

            @Override
            public Locale getLocale() {
                return Locale.ROOT;
            }
        };

        return new JaggerContext(env);
    }

    private static final Messager NOOP_MESSAGER = new Messager() {
        @Override
        public void printMessage(Diagnostic.Kind kind, CharSequence msg) {}

        @Override
        public void printMessage(Diagnostic.Kind kind, CharSequence msg, Element e) {}

        @Override
        public void printMessage(Diagnostic.Kind kind, CharSequence msg, Element e, AnnotationMirror a) {}

        @Override
        public void printMessage(
                Diagnostic.Kind kind, CharSequence msg, Element e, AnnotationMirror a, AnnotationValue v) {}
    };
}
