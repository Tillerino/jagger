package org.tillerino.jagger.processor;

import static javax.tools.Diagnostic.Kind.ERROR;

import com.google.auto.service.AutoService;
import com.palantir.javapoet.MethodSpec;
import com.palantir.javapoet.TypeSpec;
import com.palantir.javapoet.TypeSpec.Builder;
import java.io.Writer;
import java.util.*;
import java.util.ServiceLoader.Provider;
import java.util.stream.Collectors;
import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.ProcessingEnvironment;
import javax.annotation.processing.Processor;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.*;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.SimpleElementVisitor14;
import javax.tools.JavaFileObject;
import org.tillerino.jagger.annotations.JsonConfig;
import org.tillerino.jagger.processor.GeneratedClass.WriteFileJob;
import org.tillerino.jagger.processor.ext.BlueprintConfigurator;
import org.tillerino.jagger.processor.ext.JaggerPlugin;
import org.tillerino.jagger.processor.ext.PrototypeKind.CodeGeneratorContext;
import org.tillerino.jagger.processor.features.CodeGeneration;
import org.tillerino.jagger.processor.features.Templates;
import org.tillerino.jagger.processor.util.Annotations.AnnotationMirrorWrapper;
import org.tillerino.jagger.processor.util.EhType;

@AutoService(Processor.class)
public class JaggerProcessor extends AbstractProcessor {

    JaggerContext ctx;

    Set<String> generatedClasses = new LinkedHashSet<>();

    List<JaggerPlugin> plugins;

    private void setupContext(ProcessingEnvironment processingEnv) {
        if (ctx != null) {
            return;
        }

        ctx = new JaggerContext(processingEnv);

        plugins.forEach(plugin -> plugin.configure(ctx));
    }

    @Override
    public SourceVersion getSupportedSourceVersion() {
        return SourceVersion.latestSupported();
    }

    @Override
    public Set<String> getSupportedAnnotationTypes() {
        plugins = ServiceLoader.load(JaggerPlugin.class, JaggerProcessor.class.getClassLoader()).stream()
                .map(Provider::get)
                .peek(plugin -> {
                    if (isJaggerDebug()) {
                        System.out.println("Detected JaggerPlugin: " + plugin);
                    }
                })
                .toList();

        return plugins.stream()
                .flatMap(plugin -> plugin.getSupportedAnnotationTypes().stream())
                .collect(Collectors.toSet());
    }

    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
        long start = System.currentTimeMillis();
        setupContext(processingEnv);
        findClassesCompiledByUs(roundEnv);
        collectPrototypelessBlueprints(roundEnv);
        collectPrototypeDetectors(roundEnv);
        // blueprint configurators run later so they can modify results of prototype detectors
        runBlueprintConfigurators(roundEnv);

        List<WriteFileJob> jobs = generateCode();
        long start2 = System.currentTimeMillis();
        writeFiles(jobs);
        if (isJaggerDebug()) {
            long end = System.currentTimeMillis();
            System.out.printf("Jagger processor took %sms (%s ms writing files)%n", end - start, end - start2);
        }
        return true;
    }

    private void writeFiles(List<WriteFileJob> jobs) {
        // Writing files takes up more than half of the total processor time in the blown up test runs.
        // I tried parallelizing this, but somehow that turned out slower.
        // Care: createSourceFile cannot be parallelized, only the bit after.
        for (WriteFileJob job : jobs) {
            try {
                JavaFileObject file = processingEnv.getFiler().createSourceFile(job.filename());

                try (Writer writer = file.openWriter()) {
                    job.javaPoetFile().writeTo(writer);
                }
            } catch (Exception e) {
                logError(e, job.source());
            }
        }
    }

    private void findClassesCompiledByUs(RoundEnvironment roundEnv) {
        for (Element rootElement : roundEnv.getRootElements()) {
            rootElement.accept(
                    new SimpleElementVisitor14<>() {
                        @Override
                        public Object visitType(TypeElement e, Object o) {
                            ctx.classesCompiledByUs.add(e);
                            for (Element enclosedElement : e.getEnclosedElements()) {
                                enclosedElement.accept(this, o);
                            }
                            return null;
                        }
                    },
                    null);
        }
    }

    private void collectPrototypelessBlueprints(RoundEnvironment roundEnv) {
        roundEnv.getElementsAnnotatedWith(JsonConfig.class).forEach(element -> {
            if (!(element instanceof TypeElement type)
                    || generatedClasses.contains(type.getQualifiedName().toString())) {
                return;
            }
            try {
                ctx.blueprint(EhType.from(type, ctx));
            } catch (Exception e) {
                logError(e, element);
            }
        });
    }

    private void collectPrototypeDetectors(RoundEnvironment roundEnv) {
        Set<TypeElement> types = elementsAnnotatedWith(roundEnv, ctx.prototypeDetectors.keySet()).stream()
                .filter(elem -> elem.getKind() == ElementKind.METHOD)
                .map(el -> (TypeElement) el.getEnclosingElement())
                .collect(Collectors.toCollection(LinkedHashSet::new));
        for (TypeElement type : types) {
            if (generatedClasses.contains(type.getQualifiedName().toString())) {
                continue;
            }
            try {
                ctx.blueprint(EhType.from(type, ctx));
            } catch (Exception e) {
                logError(e, type);
            }
        }
    }

    private void runBlueprintConfigurators(RoundEnvironment roundEnv) {
        Set<? extends Element> allElements = elementsAnnotatedWith(roundEnv, ctx.blueprintConfigurators.keySet());
        for (TypeElement type : ElementFilter.typesIn(allElements)) {
            if (generatedClasses.contains(type.getQualifiedName().toString())) {
                continue;
            }
            for (AnnotationMirror annotationMirror : type.getAnnotationMirrors()) {
                BlueprintConfigurator configurator = ctx.blueprintConfigurators.get(
                        annotationMirror.getAnnotationType().toString());
                if (configurator == null) {
                    continue;
                }
                configurator.configure(
                        ctx.blueprint(EhType.from(type, ctx)), new AnnotationMirrorWrapper(annotationMirror, ctx));
            }
        }
    }

    private Set<? extends Element> elementsAnnotatedWith(
            RoundEnvironment roundEnv, Collection<String> annotationTypes) {
        TypeElement[] allAnnotations = annotationTypes.stream()
                .map(ctx.elements::getTypeElement)
                .filter(Objects::nonNull)
                .toArray(TypeElement[]::new);
        return roundEnv.getElementsAnnotatedWithAny(allAnnotations);
    }

    private List<WriteFileJob> generateCode() {
        // blueprints are sorted so that the providers from breaking up circles remain in stable places. blueprints
        // with auto-templates are generated last, since other blueprints may add prototypes to them while generating.
        record SortedBlueprint(JaggerBlueprint blueprint, boolean hasAutoTemplates, String qualifiedName) {}
        ArrayList<SortedBlueprint> blueprintsSorted = new ArrayList<>();
        for (JaggerBlueprint blueprint : ctx.blueprints.values()) {
            if (ctx.classesCompiledByUs.contains(blueprint.typeElement)
                    && generatedClasses.add(blueprint.generatedClassName())) {
                blueprintsSorted.add(new SortedBlueprint(
                        blueprint,
                        Templates.hasAutoTemplates(blueprint),
                        blueprint.typeElement.getQualifiedName().toString()));
            }
        }
        blueprintsSorted.sort(Comparator.comparing((SortedBlueprint b) -> b.hasAutoTemplates ? 1 : 0)
                .thenComparing(b -> b.qualifiedName));

        List<GeneratedClass> toBeWritten = new ArrayList<>();
        for (SortedBlueprint s : blueprintsSorted) {
            JaggerBlueprint blueprint = s.blueprint;
            if (CodeGeneration.shouldImplement(blueprint.config)
                    && blueprint.prototypes.stream().anyMatch(p -> p.kind().isGenerated())) {
                try {
                    toBeWritten.add(generateMethods(blueprint));
                } catch (Exception e) {
                    logError(e, blueprint.typeElement);
                }
            }
        }

        // Classes' constructors might need each other as arguments. This is tricky.
        // First, we break up cyclic dependencies with providers.
        Map<JaggerBlueprint, GeneratedClass> others =
                toBeWritten.stream().collect(Collectors.toMap(gc -> gc.blueprint, gc -> gc));

        for (GeneratedClass generatedClass : toBeWritten) {
            generatedClass.breakCircle(new LinkedHashSet<>(), generatedClass.blueprint, others);
        }

        // Then we propagate through the dependency graph if classes require args for the constructor:
        // Once one class requires args for a constructor, dependent classes cannot initialize that class in a field,
        // and need to get an instance passed to their constructor.
        for (boolean changed = true; changed; ) {
            changed = false;
            for (GeneratedClass generatedClass : toBeWritten) {
                changed |= generatedClass.propagateRequiresArgsForConstructor(others);
            }
        }

        List<WriteFileJob> jobs = new ArrayList<>();
        for (GeneratedClass generatedClass : toBeWritten) {
            try {
                jobs.add(finishGeneration(generatedClass, others));
            } catch (Exception e) {
                logError(e, generatedClass.blueprint.typeElement);
            }
        }
        return jobs;
    }

    private GeneratedClass generateMethods(JaggerBlueprint blueprint) {
        Builder classBuilder = TypeSpec.classBuilder(blueprint.className.nameInCompilationUnit() + "Impl")
                .addModifiers(Modifier.PUBLIC);
        ctx.codeGeneration.addClassAnnotations(blueprint.config, classBuilder);
        ctx.codeGeneration.addSuper(blueprint.typeElement, classBuilder);
        GeneratedClass generatedClass = new GeneratedClass(classBuilder, ctx, blueprint);
        // we use an index here, since auto-templates can extend the list while we are generating
        for (int i = 0; i < blueprint.prototypes.size(); i++) {
            JaggerPrototype prototype = blueprint.prototypes.get(i);
            try {
                if (!CodeGeneration.shouldImplement(prototype)) {
                    // method is implemented by user and can be used by us
                    continue;
                }
                classBuilder.addMethod(generateMethod(prototype, generatedClass));
            } catch (Exception ex) {
                logError(ex, prototype.trigger().element());
            }
        }
        return generatedClass;
    }

    private WriteFileJob finishGeneration(GeneratedClass generatedClass, Map<JaggerBlueprint, GeneratedClass> others) {
        generatedClass.buildFields(others);
        ctx.codeGeneration.addRequiredConstructors(generatedClass);
        WriteFileJob job = generatedClass.getJob();
        generatedClass.verificationForBlueprint.finish();
        return job;
    }

    private MethodSpec generateMethod(JaggerPrototype method, GeneratedClass generatedClass) {
        MethodSpec.Builder methodBuilder =
                ctx.codeGeneration.getMethodBuilder(method.method(), method.overrides(), method.config());
        methodBuilder.addCode(method.kind()
                .generateCode(new CodeGeneratorContext(ctx, method, generatedClass))
                .build());
        return methodBuilder.build();
    }

    private void logError(String msg, Element element) {
        processingEnv.getMessager().printMessage(ERROR, msg != null ? msg : "(null)", element);
    }

    private void logError(Exception e, Element element) {
        String msg = e != null ? e.getMessage() : null;
        if (isJaggerDebug()) {
            e.printStackTrace();
        }
        logError(msg, element);
    }

    public static boolean isJaggerDebug() {
        return System.getenv("JAGGER_DEBUG") != null;
    }

    public record Trigger(Element element) {}
}
