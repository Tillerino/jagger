package org.tillerino.jagger.processor.features;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.lang.model.element.*;
import javax.lang.model.util.ElementFilter;
import org.tillerino.jagger.processor.JaggerContext;
import org.tillerino.jagger.processor.config.AnyConfig;
import org.tillerino.jagger.processor.util.Accessor;
import org.tillerino.jagger.processor.util.Accessor.AccessorKind;
import org.tillerino.jagger.processor.util.Accessor.ElementAccessor;
import org.tillerino.jagger.processor.util.Accessor.ReadAccessor;
import org.tillerino.jagger.processor.util.EhType;
import org.tillerino.jagger.processor.util.EhType.DeclaredEhType;
import org.tillerino.jagger.processor.util.EhType.TypeVar;
import org.tillerino.jagger.processor.util.Exceptions;

public class Properties {
    protected final JaggerContext ctx;

    public Properties(JaggerContext ctx) {
        this.ctx = ctx;
    }

    public List<OutputProperty> outputProperties(EhType type, AnyConfig config) {
        List<OutputProperty> properties = ctx.properties.listReadAccessors(type).entrySet().stream()
                .map(entry -> {
                    String canonicalName = entry.getKey();
                    ReadAccessor accessor = entry.getValue();
                    AnyConfig propertyConfig = AnyConfig.fromAccessorConsideringField(
                                    accessor, accessor.name(), type, canonicalName, ctx)
                            .merge(config);
                    String externalName = PropertyName.resolvePropertyName(propertyConfig, canonicalName);
                    return new OutputProperty(canonicalName, externalName, accessor, propertyConfig);
                })
                .toList();

        Comparator<OutputProperty> orderComparator =
                Comparator.comparing(OutputProperty::externalName, PropertyOrder.comparator(config));
        return properties.stream().sorted(orderComparator).toList();
    }

    public Map<String, Accessor.ReadAccessor> listReadAccessors(EhType type) {
        if (!(type instanceof DeclaredEhType declaredType)) {
            throw Exceptions.unexpected();
        }

        Map<String, Accessor.ReadAccessor> accessors = new LinkedHashMap<>();

        for (DeclaredEhType directSupertype : type.superTypes()) {
            accessors.putAll(listReadAccessors(directSupertype));
        }

        Map<TypeVar, EhType> typeBindings = declaredType.typeBindings();

        TypeElement typeElement = declaredType.element();
        if (typeElement.getKind() == ElementKind.RECORD) {
            for (RecordComponentElement recordComponent : typeElement.getRecordComponents()) {
                EhType t = EhType.from(recordComponent.asType(), ctx);
                accessors.put(
                        recordComponent.getSimpleName().toString(),
                        new ElementAccessor(
                                t.applyTypeBindings(typeBindings), recordComponent.getAccessor(), AccessorKind.GETTER));
            }
        }

        for (VariableElement field : ElementFilter.fieldsIn(typeElement.getEnclosedElements())) {
            if (field.getModifiers().contains(Modifier.STATIC)
                    || field.getModifiers().contains(Modifier.TRANSIENT)
                    || !field.getModifiers().contains(Modifier.PUBLIC)) {
                continue;
            }
            EhType t = EhType.from(field.asType(), ctx);
            EhType fieldType = t.applyTypeBindings(typeBindings);
            accessors.put(field.getSimpleName().toString(), new ElementAccessor(fieldType, field, AccessorKind.FIELD));
        }

        for (ExecutableElement method : ElementFilter.methodsIn(typeElement.getEnclosedElements())) {
            if (isGetter(method)) {
                String propertyName =
                        getPropertyNameFromGetter(method.getSimpleName().toString());
                EhType t = EhType.from(method.getReturnType(), ctx);
                accessors.put(
                        propertyName,
                        new Accessor.ElementAccessor(
                                t.applyTypeBindings(typeBindings), method, Accessor.AccessorKind.GETTER));
            }
        }

        return accessors;
    }

    public Map<String, Accessor.WriteAccessor> listWriteAccessors(EhType type) {
        if (!(type instanceof DeclaredEhType declaredType)) {
            throw Exceptions.unexpected();
        }

        Map<String, Accessor.WriteAccessor> accessors = new LinkedHashMap<>();

        for (DeclaredEhType directSupertype : type.superTypes()) {
            accessors.putAll(listWriteAccessors(directSupertype));
        }

        Map<TypeVar, EhType> typeBindings = declaredType.typeBindings();

        for (VariableElement field :
                ElementFilter.fieldsIn(declaredType.element().getEnclosedElements())) {
            if (field.getModifiers().contains(Modifier.STATIC)
                    || field.getModifiers().contains(Modifier.TRANSIENT)
                    || field.getModifiers().contains(Modifier.FINAL)
                    || !field.getModifiers().contains(Modifier.PUBLIC)) {
                continue;
            }
            EhType t = EhType.from(field.asType(), ctx);
            accessors.put(
                    field.getSimpleName().toString(),
                    new Accessor.ElementAccessor(
                            t.applyTypeBindings(typeBindings), field, Accessor.AccessorKind.FIELD));
        }

        for (ExecutableElement method :
                ElementFilter.methodsIn(declaredType.element().getEnclosedElements())) {
            if (method.getModifiers().contains(Modifier.STATIC)
                    || !method.getModifiers().contains(Modifier.PUBLIC)
                    || !isSetter(method)) {
                continue;
            }
            String propertyName =
                    getPropertyNameFromSetter(method.getSimpleName().toString());
            EhType t = EhType.from(method.getParameters().get(0).asType(), ctx);
            accessors.put(
                    propertyName, new ElementAccessor(t.applyTypeBindings(typeBindings), method, AccessorKind.SETTER));
        }

        return accessors;
    }

    private boolean isGetter(ExecutableElement method) {
        String name = method.getSimpleName().toString();
        return method.getParameters().isEmpty()
                && method.getReturnType().getKind() != javax.lang.model.type.TypeKind.VOID
                && (name.startsWith("get") && name.length() > 3 || name.startsWith("is") && name.length() > 2);
    }

    private boolean isSetter(ExecutableElement method) {
        String name = method.getSimpleName().toString();
        return name.startsWith("set")
                && name.length() > 3
                && method.getParameters().size() == 1
                && method.getReturnType().getKind() == javax.lang.model.type.TypeKind.VOID;
    }

    private String getPropertyNameFromGetter(String getterName) {
        if (getterName.startsWith("get")) {
            return Character.toLowerCase(getterName.charAt(3)) + getterName.substring(4);
        } else if (getterName.startsWith("is")) {
            return Character.toLowerCase(getterName.charAt(2)) + getterName.substring(3);
        }
        return getterName;
    }

    private String getPropertyNameFromSetter(String setterName) {
        return Character.toLowerCase(setterName.charAt(3)) + setterName.substring(4);
    }

    public record OutputProperty(String canonicalName, String externalName, ReadAccessor accessor, AnyConfig config) {}
}
