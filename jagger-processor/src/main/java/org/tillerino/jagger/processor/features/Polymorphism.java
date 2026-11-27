package org.tillerino.jagger.processor.features;

import java.util.*;
import java.util.stream.Collectors;
import javax.lang.model.element.Element;
import javax.lang.model.element.PackageElement;
import javax.lang.model.element.TypeElement;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.exception.ContextedRuntimeException;
import org.tillerino.jagger.processor.JaggerContext;
import org.tillerino.jagger.processor.util.Annotations.AnnotationMirrorWrapper;
import org.tillerino.jagger.processor.util.Annotations.AnnotationValueWrapper;
import org.tillerino.jagger.processor.util.EhType;
import org.tillerino.jagger.processor.util.EhType.DeclaredEhType;

public record Polymorphism(String discriminator, JsonTypeInfoId id, List<Child> children) {
    public static Optional<Polymorphism> of(TypeElement type, JaggerContext ctx) {
        Optional<AnnotationMirrorWrapper> annotationMaybe =
                ctx.annotations.findAnnotation(type, "com.fasterxml.jackson.annotation.JsonTypeInfo");
        if (annotationMaybe.isEmpty()) {
            return Optional.empty();
        }
        AnnotationMirrorWrapper annotation = annotationMaybe.get();
        JsonTypeInfoId use = annotation
                .method("use", true)
                .map(wrapper -> wrapper.asEnum(JsonTypeInfoId.class))
                .get();
        String discriminator = annotation
                .method("property", false)
                .map(wrapper -> wrapper.asString())
                .filter(StringUtils::isNotEmpty)
                .orElse(use.getDefaultPropertyName());
        List<Child> children = ctx.annotations
                .findAnnotation(type, "com.fasterxml.jackson.annotation.JsonSubTypes")
                .flatMap(subTypes -> subTypes.method("value", false))
                .map(AnnotationValueWrapper::asArray)
                .map(subTypes -> subTypes.stream()
                        .map(AnnotationValueWrapper::asAnnotation)
                        .map(subTypeAnnotation -> {
                            EhType subType = subTypeAnnotation
                                    .method("value", false)
                                    .orElseThrow()
                                    .asType();
                            Optional<String> nameFromTypeAnnotation =
                                    subTypeAnnotation.method("name", false).map(AnnotationValueWrapper::asString);
                            String name = name(
                                    use,
                                    ctx.elements.getTypeElement(
                                            subType.typeMirror().toString()),
                                    type,
                                    nameFromTypeAnnotation);
                            return new Child(subType, name);
                        })
                        .toList())
                .orElseGet(() -> {
                    if (type.getPermittedSubclasses().isEmpty()) {
                        throw new ContextedRuntimeException(
                                "Specify subclasses for " + type.getQualifiedName() + " or use a sealed interface.");
                    }
                    return type.getPermittedSubclasses().stream()
                            .map(e -> new Child(
                                    EhType.from(e, ctx),
                                    name(use, ctx.elements.getTypeElement(e.toString()), type, Optional.empty())))
                            .toList();
                });

        return Optional.of(new Polymorphism(discriminator, use, children));
    }

    static String name(JsonTypeInfoId id, TypeElement subType, TypeElement superType, Optional<String> name) {
        return switch (id) {
            case CLASS -> fullName(subType);
            case MINIMAL_CLASS -> minimalName(subType, superType);
            case SIMPLE_NAME -> name.orElseGet(subType.getSimpleName()::toString);
            case NAME -> name.orElseThrow(() -> new ContextedRuntimeException("No name specified for " + subType));
            default -> throw new ContextedRuntimeException("Unsupported id: " + id);
        };
    }

    static String fullName(TypeElement element) {
        if (element.getEnclosingElement() instanceof PackageElement p) {
            return p.getQualifiedName().toString() + "."
                    + element.getSimpleName().toString();
        }
        if (element.getEnclosingElement() instanceof TypeElement t) {
            return fullName(t) + "$" + element.getSimpleName().toString();
        }
        throw new ContextedRuntimeException("Cannot determine full name of " + element);
    }

    static String minimalName(TypeElement element, TypeElement superType) {
        if (element.getEnclosingElement() instanceof PackageElement p) {
            List<String> packageNames = new ArrayList<>();
            List<String> superPackageNames = new ArrayList<>();
            packageNames(p, packageNames);
            packageNames(superType, superPackageNames);
            while (!packageNames.isEmpty()
                    && !superPackageNames.isEmpty()
                    && packageNames.get(0).equals(superPackageNames.get(0))) {
                packageNames.remove(0);
                superPackageNames.remove(0);
            }
            return packageNames.stream().map(s -> "." + s).collect(Collectors.joining()) + "."
                    + element.getSimpleName().toString();
        }
        if (element.getEnclosingElement() instanceof TypeElement t) {
            return minimalName(t, superType) + "$" + element.getSimpleName().toString();
        }
        throw new ContextedRuntimeException("Cannot determine full name of " + element);
    }

    static void packageNames(Element element, List<String> names) {
        if (element.getEnclosingElement() != null) {
            packageNames(element.getEnclosingElement(), names);
        }
        if (element instanceof PackageElement p) {
            names.add(p.getSimpleName().toString());
        }
    }

    public record Child(EhType type, String name) {}

    public interface DeclaredTypeVisitor<T> {
        T visit(DeclaredEhType type);
    }

    /** @param visitor once this returns a non-empty, the search is aborted, and the result returned */
    public static <T> Optional<T> typeHierarchyBfs(EhType type, DeclaredTypeVisitor<Optional<T>> visitor) {
        Set<EhType> seen = new LinkedHashSet<>();
        Deque<EhType> queue = new ArrayDeque<>();
        seen.add(type);
        queue.add(type);

        while (!queue.isEmpty()) {
            EhType current = queue.pop();
            if (!(current instanceof DeclaredEhType dt)) {
                continue;
            }
            Optional<T> result = visitor.visit(dt);
            if (result.isPresent()) {
                return result;
            }
            for (DeclaredEhType supertype : dt.superTypes()) {
                if (seen.add(supertype)) {
                    queue.add(supertype);
                }
            }
        }

        return Optional.empty();
    }

    public enum JsonTypeInfoId {
        NONE(null),
        CLASS("@class"),
        MINIMAL_CLASS("@c"),
        NAME("@type"),
        SIMPLE_NAME("@type"),
        DEDUCTION(null),
        CUSTOM(null);

        private final String _defaultPropertyName;

        JsonTypeInfoId(String defProp) {
            _defaultPropertyName = defProp;
        }

        public String getDefaultPropertyName() {
            return _defaultPropertyName;
        }
    }
}
