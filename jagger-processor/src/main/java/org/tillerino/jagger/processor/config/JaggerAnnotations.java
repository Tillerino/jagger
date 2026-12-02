package org.tillerino.jagger.processor.config;

import java.util.Set;
import java.util.stream.Collectors;
import org.tillerino.jagger.annotations.JsonConfig.DelegateeMode;
import org.tillerino.jagger.annotations.JsonConfig.ImplementationMode;
import org.tillerino.jagger.annotations.JsonConfig.UnknownPropertiesMode;
import org.tillerino.jagger.annotations.JsonConfig.VerificationMode;
import org.tillerino.jagger.processor.JaggerContext;
import org.tillerino.jagger.processor.config.ConfigProperty.AnnotationConfigPropertyRetriever;
import org.tillerino.jagger.processor.config.ConfigProperty.AnnotationConfigPropertyRetriever.AnnotationPropertyRetriever;
import org.tillerino.jagger.processor.features.*;
import org.tillerino.jagger.processor.util.Annotations.AnnotationValueWrapper;

public class JaggerAnnotations {
    public static final String JSON_CONFIG = "org.tillerino.jagger.annotations.JsonConfig";

    public static void configureJaggerAnnotations(JaggerContext ctx) {
        ctx.configProperties.addConfigAnnotation(
                AnyConfig.USES,
                JSON_CONFIG,
                ann -> ann.method("uses", true)
                        .map(AnnotationValueWrapper::asArray)
                        .map(classNames -> classNames.isEmpty()
                                ? Set.of()
                                : classNames.stream()
                                        .map(className -> ctx.elements.getTypeElement(
                                                className.asType().typeMirror().toString()))
                                        .collect(Collectors.toUnmodifiableSet())));

        ctx.configProperties.addConfigAnnotation(
                UnknownProperties.UNKNOWN_PROPERTIES,
                JSON_CONFIG,
                enumRetriever("unknownProperties", UnknownPropertiesMode.class));

        ctx.configProperties.addConfigAnnotation(
                CodeGeneration.IMPLEMENT, JSON_CONFIG, enumRetriever("implement", ImplementationMode.class));

        ctx.configProperties.addConfigAnnotation(
                CodeGeneration.ON_GENERATED_CLASS,
                JSON_CONFIG,
                ann -> ann.method("onGeneratedClass", false)
                        .map(AnnotationValueWrapper::asArray)
                        .map(arr -> arr.isEmpty()
                                ? Set.of()
                                : arr.stream()
                                        .map(classValue -> ctx.elements.getTypeElement(
                                                classValue.asType().typeMirror().toString()))
                                        .collect(ConfigProperty.toUnmodifiableSet())));

        ctx.configProperties.addConfigAnnotation(
                CodeGeneration.ON_GENERATED_CONSTRUCTOR,
                JSON_CONFIG,
                ann -> ann.method("onGeneratedConstructors", false)
                        .map(AnnotationValueWrapper::asArray)
                        .map(arr -> arr.isEmpty()
                                ? Set.of()
                                : arr.stream()
                                        .map(classValue -> ctx.elements.getTypeElement(
                                                classValue.asType().typeMirror().toString()))
                                        .collect(ConfigProperty.toUnmodifiableSet())));

        ctx.configProperties.addConfigAnnotation(
                CodeGeneration.ADD_GENERATED_ANNOTATION_TO_CLASS,
                JSON_CONFIG,
                ann -> ann.method("addGeneratedAnnotationToClass", false).map(AnnotationValueWrapper::asBoolean));

        ctx.configProperties.addConfigAnnotation(
                CodeGeneration.ADD_GENERATED_ANNOTATION_TO_METHODS,
                JSON_CONFIG,
                ann -> ann.method("addGeneratedAnnotationToMethods", false).map(AnnotationValueWrapper::asBoolean));

        ctx.configProperties.addConfigAnnotation(
                Delegation.DELEGATE_TO, JSON_CONFIG, enumRetriever("delegateTo", DelegateeMode.class));

        ctx.configProperties.addConfigAnnotation(
                Verification.VERIFY_SYMMETRY, JSON_CONFIG, enumRetriever("verifySymmetry", VerificationMode.class));

        ctx.configProperties.addConfig(
                ctx.codeGeneration.provider,
                new AnnotationConfigPropertyRetriever<>(
                        JSON_CONFIG, ann -> ann.method("provider", false).map(AnnotationValueWrapper::asType)));
    }

    private static <T extends Enum<T>> AnnotationPropertyRetriever<T> enumRetriever(String method, Class<T> enumClass) {
        return ann -> ann.method(method, false).map(annotationValueWrapper -> annotationValueWrapper.asEnum(enumClass));
    }
}
