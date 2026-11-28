package org.tillerino.jagger.processor.features;

import java.util.*;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeKind;
import javax.lang.model.util.ElementFilter;
import org.apache.commons.lang3.exception.ContextedRuntimeException;
import org.tillerino.jagger.annotations.Nullable;
import org.tillerino.jagger.processor.GeneratedClass;
import org.tillerino.jagger.processor.JaggerContext;
import org.tillerino.jagger.processor.JaggerPrototype;
import org.tillerino.jagger.processor.features.Converters.Converter;
import org.tillerino.jagger.processor.features.Converters.ConverterPrototypeKind;
import org.tillerino.jagger.processor.features.Converters.Direction;
import org.tillerino.jagger.processor.util.EhType;
import org.tillerino.jagger.processor.util.EhType.DeclaredEhType;
import org.tillerino.jagger.processor.util.EhType.TypeVar;
import org.tillerino.jagger.processor.util.Exceptions;
import org.tillerino.jagger.processor.util.Expr;
import org.tillerino.jagger.processor.util.InstantiatedMethod;
import org.tillerino.jagger.processor.util.InstantiatedVariable;

public class Creators {
    protected final JaggerContext ctx;

    protected final Map<TypeElement, Optional<Converter>> jsonValueMethodCache = new LinkedHashMap<>();

    public Creators(JaggerContext ctx) {
        this.ctx = ctx;
    }

    private @Nullable Creator findJsonCreatorMethod(EhType tm) {
        if (!(tm instanceof DeclaredEhType dt)) {
            return null;
        }
        Map<TypeVar, EhType> typeBindings = dt.typeBindings();
        for (ExecutableElement constructor : ElementFilter.constructorsIn(dt.enclosedElements())) {
            Optional<JsonCreatorMode> annotation = jsonCreatorType(constructor);
            if (annotation.isEmpty()) {
                continue;
            }
            return Creator.of(
                    annotation.get(),
                    ctx.generics.instantiateMethod(constructor, typeBindings).withReturnType(tm));
        }
        for (InstantiatedMethod method : dt.ownMethods()) {
            Optional<JsonCreatorMode> annotation = jsonCreatorType(method.element());
            if (annotation.isEmpty()
                    || method.returnType().kind() == TypeKind.VOID
                    || !method.element().getModifiers().contains(javax.lang.model.element.Modifier.STATIC)) {
                continue;
            }
            // Cannot instantiate with type bindings from class.
            // Need to infer from return type.
            Map<TypeVar, EhType> methodTypeVars = new LinkedHashMap<>();
            if (!ctx.generics.typeBindingsSatisfyingEquality(
                    tm, method.returnType(), methodTypeVars, method.freeTypeVars(), true)) {
                continue;
            }
            return Creator.of(annotation.get(), ctx.generics.applyTypeBindings(method, methodTypeVars));
        }
        return null;
    }

    private Optional<JsonCreatorMode> jsonCreatorType(ExecutableElement element) {
        return ctx.annotations
                .findAnnotation(element, "com.fasterxml.jackson.annotation.JsonCreator")
                .map(wrapper -> wrapper.method("mode", true)
                        .orElseThrow(Exceptions::unexpected)
                        .asEnum(JsonCreatorMode.class))
                .filter(mode -> mode != JsonCreatorMode.DISABLED);
    }

    public @Nullable Converter findConverterStyle(
            EhType targetType, JaggerPrototype caller, GeneratedClass generatedClass, Set<String> avn) {
        Creator jsonCreatorMethod = findJsonCreatorMethod(targetType);
        if (jsonCreatorMethod instanceof Creator.Converter converter) {
            InstantiatedMethod method = converter.method();
            InstantiatedVariable firstParameter = method.parameters().get(0);
            return new Converter(
                    toConvert -> method.callStaticFindingArguments(caller, List.of(toConvert), generatedClass, avn),
                    method.unaryOperatorReference(),
                    method.returnType(),
                    firstParameter.type(),
                    firstParameter.isNullable());
        }
        return null;
    }

    public @Nullable Creator.Properties findPropertiesStyle(EhType type) {
        Creator jsonCreatorMethod = findJsonCreatorMethod(type);
        if (jsonCreatorMethod instanceof Creator.Properties p) {
            return p;
        }
        return null;
    }

    public @Nullable Converter findJsonValueMethod(EhType dtoType) {
        if (!(dtoType instanceof DeclaredEhType dt) || !dt.typeArguments().isEmpty()) {
            return doFindJsonValueMethod(dtoType).orElse(null);
        }
        return jsonValueMethodCache
                .computeIfAbsent(dt.element(), dtoType1 -> doFindJsonValueMethod(dtoType))
                .orElse(null);
    }

    private Optional<Converter> doFindJsonValueMethod(EhType dtoType) {
        return Polymorphism.typeHierarchyBfs(dtoType, type -> {
            for (InstantiatedMethod method : type.ownMethods()) {
                if (method.findAnnotation("com.fasterxml.jackson.annotation.JsonValue")
                                .isPresent()
                        && method.parameters().isEmpty()
                        && method.returnType().kind() != TypeKind.VOID) {
                    return Optional.of(new Converter(
                            method::call, method.unaryOperatorReference(), dtoType, method.returnType(), false));
                }
            }
            return Optional.empty();
        });
    }

    public Optional<Expr> findConverterLambda(
            ConverterPrototypeKind kind, JaggerPrototype caller, GeneratedClass generatedClass, Set<String> avn) {
        Converter converter = kind.direction() == Direction.INPUT
                ? findConverterStyle(kind.internalType(), caller, generatedClass, avn)
                : findJsonValueMethod(kind.internalType());
        return converter != null ? Optional.of(converter.lambda()) : Optional.empty();
    }

    public sealed interface Creator {
        static Creator of(JsonCreatorMode mode, InstantiatedMethod method) {
            return switch (mode) {
                case DEFAULT -> method.parameters().size() == 1 ? new Converter(method) : new Properties(method);
                case DELEGATING -> new Converter(method);
                case PROPERTIES -> new Properties(method);
                default -> throw new ContextedRuntimeException(String.valueOf(mode));
            };
        }

        record Converter(InstantiatedMethod method) implements Creator {}

        record Properties(InstantiatedMethod method) implements Creator {}
    }

    public enum JsonCreatorMode {
        DEFAULT,
        DELEGATING,
        PROPERTIES,
        DISABLED
    }
}
