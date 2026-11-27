package org.tillerino.jagger.processor.features;

import java.util.*;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeKind;
import javax.lang.model.util.ElementFilter;
import org.apache.commons.lang3.exception.ContextedRuntimeException;
import org.tillerino.jagger.processor.GeneratedClass;
import org.tillerino.jagger.processor.JaggerContext;
import org.tillerino.jagger.processor.JaggerPrototype;
import org.tillerino.jagger.processor.config.ConfigProperty.LocationKind;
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

    private Optional<Creator> findJsonCreatorMethod(EhType tm) {
        if (!(tm instanceof DeclaredEhType dt)) {
            return Optional.empty();
        }
        Map<TypeVar, EhType> typeBindings = dt.typeBindings();
        for (ExecutableElement constructor :
                ElementFilter.constructorsIn(dt.element().getEnclosedElements())) {
            Optional<JsonCreatorMode> annotation = jsonCreatorType(constructor);
            if (annotation.isEmpty()) {
                continue;
            }
            return Optional.of(Creator.of(
                    annotation.get(),
                    ctx.generics
                            .instantiateMethod(constructor, typeBindings, LocationKind.CREATOR)
                            .withReturnType(tm)));
        }
        for (ExecutableElement method : ElementFilter.methodsIn(dt.element().getEnclosedElements())) {
            Optional<JsonCreatorMode> annotation = jsonCreatorType(method);
            if (annotation.isEmpty()
                    || method.getReturnType().getKind() == TypeKind.VOID
                    || !method.getModifiers().contains(javax.lang.model.element.Modifier.STATIC)) {
                continue;
            }
            // Cannot instantiate with type bindings from class.
            // Need to infer from return type.
            InstantiatedMethod methodWithTypeTypeVars =
                    ctx.generics.instantiateMethod(method, typeBindings, LocationKind.CREATOR);
            Map<TypeVar, EhType> methodTypeVars = new LinkedHashMap<>();
            if (!ctx.generics.typeBindingsSatisfyingEquality(
                    tm,
                    methodWithTypeTypeVars.returnType(),
                    methodTypeVars,
                    methodWithTypeTypeVars.freeTypeVars(),
                    true)) {
                continue;
            }
            return Optional.of(Creator.of(
                    annotation.get(), ctx.generics.applyTypeBindings(methodWithTypeTypeVars, methodTypeVars)));
        }
        return Optional.empty();
    }

    private Optional<JsonCreatorMode> jsonCreatorType(ExecutableElement element) {
        return ctx.annotations
                .findAnnotation(element, "com.fasterxml.jackson.annotation.JsonCreator")
                .map(wrapper -> wrapper.method("mode", true)
                        .orElseThrow(Exceptions::unexpected)
                        .asEnum(JsonCreatorMode.class))
                .filter(mode -> mode != JsonCreatorMode.DISABLED);
    }

    public Optional<Converter> findConverterStyle(
            EhType targetType, JaggerPrototype caller, GeneratedClass generatedClass, Set<String> avn) {
        return findJsonCreatorMethod(targetType)
                .filter(Creator.Converter.class::isInstance)
                .map(creator -> {
                    InstantiatedMethod method = ((Creator.Converter) creator).method();
                    InstantiatedVariable firstParameter = method.parameters().get(0);
                    return new Converter(
                            toConvert ->
                                    method.callStaticFindingArguments(caller, List.of(toConvert), generatedClass, avn),
                            method.unaryOperatorReference(),
                            method.returnType(),
                            firstParameter.type(),
                            firstParameter.isNullable());
                });
    }

    public Optional<Creator.Properties> findPropertiesStyle(EhType type) {
        return findJsonCreatorMethod(type)
                .filter(Creator.Properties.class::isInstance)
                .map(Creator.Properties.class::cast);
    }

    public Optional<Converter> findJsonValueMethod(EhType dtoType) {
        if (!(dtoType instanceof DeclaredEhType dt) || !dt.typeArguments().isEmpty()) {
            return doFindJsonValueMethod(dtoType);
        }
        return jsonValueMethodCache.computeIfAbsent(dt.element(), dtoType1 -> doFindJsonValueMethod(dtoType));
    }

    private Optional<Converter> doFindJsonValueMethod(EhType dtoType) {
        return Polymorphism.typeHierarchyBfs(dtoType, type -> {
            for (InstantiatedMethod method : ctx.generics.instantiateMethods(type, LocationKind.BLUEPRINT)) {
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
        return (kind.direction() == Direction.INPUT
                        ? findConverterStyle(kind.internalType(), caller, generatedClass, avn)
                        : findJsonValueMethod(kind.internalType()))
                .map(Converter::lambda);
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
