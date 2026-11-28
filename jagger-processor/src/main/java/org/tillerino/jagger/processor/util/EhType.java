package org.tillerino.jagger.processor.util;

import com.squareup.javapoet.ClassName;
import com.squareup.javapoet.TypeName;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.lang.model.element.*;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.PrimitiveType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.TypeVariable;
import javax.lang.model.type.WildcardType;
import javax.lang.model.util.ElementFilter;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;
import lombok.experimental.Accessors;
import org.apache.commons.lang3.StringUtils;
import org.tillerino.jagger.processor.JaggerContext;
import org.tillerino.jagger.processor.util.EhType.DeclaredEhType.*;

/**
 * Like {@link javax.lang.model.type.TypeMirror}, but is bound to a processing context. Through the context, it
 * implements equals and hashcode (hence "Eh").
 */
public sealed interface EhType {
    @Nonnull
    TypeMirror typeMirror();

    TypeKind kind();

    boolean isAssignableTo(EhType other);

    EhType erasure();

    /** Determines if there can be a {@code Class<T>} for a type T. */
    boolean canBeClassArg();

    default List<DeclaredEhType> superTypes() {
        return List.of();
    }

    default @Nullable DeclaredEhType fromHierarchy(TypeElement superElement) {
        if (superElement == null) {
            return null;
        }
        if (this instanceof DeclaredEhType dt && dt.element.equals(superElement)) {
            return dt;
        }
        for (DeclaredEhType superType : superTypes()) {
            if (superType.element.equals(superElement)) {
                return superType;
            }
            DeclaredEhType sub = superType.fromHierarchy(superElement);
            if (sub != null) {
                return sub;
            }
        }
        return null;
    }

    EhType applyTypeBindings(Map<TypeVar, EhType> typeBindings);

    /** A plain name that can be used for method or variable names. */
    default String plainName() {
        if (this instanceof PrimitiveEhType primitive) {
            return "Primitive" + StringUtils.capitalize(primitive.typeMirror().toString());
        }
        if (this instanceof ArrayEhType array) {
            return "ArrayOf" + array.componentType().plainName();
        }
        if (this instanceof DeclaredEhType declared) {
            StringBuilder name = new StringBuilder(declared.element().getSimpleName());
            boolean first = true;
            for (EhType typeArgument : declared.typeArguments()) {
                name.append(first ? "Of" : "And").append(typeArgument.plainName());
                first = false;
            }
            return name.toString();
        }
        throw new IllegalArgumentException("Unsupported type: " + this);
    }

    default TypeName javapoet() {
        return ClassName.get(typeMirror());
    }

    default boolean isEnum() {
        if (!(this instanceof DeclaredEhType dt)) {
            return false;
        }
        return dt.element.getKind() == ElementKind.ENUM;
    }

    static EhType from(TypeMirror typeMirror, JaggerContext ctx) {
        EhType t =
                switch (typeMirror.getKind()) {
                    case DECLARED -> new DeclaredEhType((DeclaredType) typeMirror, ctx);
                    case TYPEVAR -> TypeVar.of((TypeVariable) typeMirror, ctx);
                    case ARRAY -> new ArrayEhType((ArrayType) typeMirror, ctx);
                    case WILDCARD -> new WildcardEhType((WildcardType) typeMirror, ctx);
                    case VOID -> new VoidEhType(typeMirror);
                    default ->
                        typeMirror.getKind().isPrimitive()
                                ? new PrimitiveEhType((PrimitiveType) typeMirror, ctx)
                                : new ErrorEhType(typeMirror);
                };
        return ctx.internalize(t);
    }

    static DeclaredEhType from(TypeElement element, JaggerContext ctx) {
        return ctx.internalize(new DeclaredEhType(null, element, List.of(), ctx));
    }

    static DeclaredEhType from(TypeElement element, List<EhType> typeArguments, JaggerContext ctx) {
        return ctx.internalize(new DeclaredEhType(null, element, typeArguments, ctx));
    }

    static TypeVar from(TypeParameterElement tp, JaggerContext ctx) {
        return ctx.internalize(TypeVar.of(tp, ctx));
    }

    static TypeVar from(TypeVariable tv, JaggerContext ctx) {
        return ctx.internalize(TypeVar.of(tv, ctx));
    }

    @EqualsAndHashCode
    @ToString
    @Accessors(fluent = true)
    final class DeclaredEhType implements EhType {
        @EqualsAndHashCode.Exclude
        @Nullable
        private volatile DeclaredType typeMirror;

        @EqualsAndHashCode.Exclude
        private final JaggerContext ctx;

        @Getter
        private final TypeElement element;

        @Getter
        private final List<EhType> typeArguments;

        /** The enclosing type for non-static member types, or {@code null} for top-level/static types. */
        @Getter
        @Nullable
        private final DeclaredEhType enclosingType;

        @EqualsAndHashCode.Exclude
        @Getter
        private final Map<TypeVar, EhType> typeBindings;

        @EqualsAndHashCode.Exclude
        @Nullable
        private volatile List<DeclaredEhType> superTypesCache;

        @EqualsAndHashCode.Exclude
        @Nullable
        private volatile List<InstantiatedMethod> ownMethodsCache;

        @EqualsAndHashCode.Exclude
        @Nullable
        private volatile List<? extends Element> enclosedElementsCache;

        private DeclaredEhType(DeclaredType typeMirror, JaggerContext ctx) {
            this.element = (TypeElement) typeMirror.asElement();
            this.typeMirror = typeMirror;
            this.ctx = ctx;
            this.typeArguments = typeMirror.getTypeArguments().stream()
                    .map(t -> EhType.from(t, ctx))
                    .toList();
            TypeMirror enclosing = typeMirror.getEnclosingType();
            this.enclosingType =
                    enclosing.getKind() == TypeKind.DECLARED ? new DeclaredEhType((DeclaredType) enclosing, ctx) : null;
            this.typeBindings = recordTypeBindings(enclosingType, element, typeArguments, ctx);
        }

        private DeclaredEhType(
                @Nullable DeclaredEhType enclosingType,
                TypeElement element,
                List<EhType> typeArguments,
                JaggerContext ctx) {
            this.element = element;
            this.typeMirror = null;
            this.ctx = ctx;
            this.typeArguments = typeArguments;
            this.enclosingType = enclosingType;
            this.typeBindings = recordTypeBindings(enclosingType, element, typeArguments, ctx);
        }

        private static LinkedHashMap<TypeVar, EhType> recordTypeBindings(
                @Nullable DeclaredEhType enclosingType,
                TypeElement element,
                List<EhType> typeArguments,
                JaggerContext ctx) {
            LinkedHashMap<TypeVar, EhType> typeBindings = new LinkedHashMap<>();
            if (enclosingType != null) {
                typeBindings.putAll(enclosingType.typeBindings);
            }
            for (int i = 0; i < typeArguments.size(); i++) {
                TypeMirror type = element.getTypeParameters().get(i).asType();
                if (type instanceof TypeVariable tVar) {
                    typeBindings.put(new TypeVar(tVar, ctx), typeArguments.get(i));
                }
            }
            return typeBindings;
        }

        @Override
        @Nonnull
        public DeclaredType typeMirror() {
            DeclaredType local = typeMirror;
            if (local == null) {
                TypeMirror[] typeArguments =
                        this.typeArguments.stream().map(EhType::typeMirror).toArray(TypeMirror[]::new);
                local = enclosingType == null
                        ? ctx.types.getDeclaredType(element, typeArguments)
                        : ctx.types.getDeclaredType((DeclaredType) enclosingType.typeMirror(), element, typeArguments);
                typeMirror = local;
            }
            return local;
        }

        @Override
        public TypeKind kind() {
            return TypeKind.DECLARED;
        }

        @Override
        public boolean isAssignableTo(EhType other) {
            return ctx.types.isAssignable(this.typeMirror(), other.typeMirror());
        }

        @Override
        public EhType erasure() {
            return EhType.from(ctx.types.erasure(typeMirror()), ctx);
        }

        @Override
        public boolean canBeClassArg() {
            return typeArguments.isEmpty();
        }

        @Override
        public List<DeclaredEhType> superTypes() {
            List<DeclaredEhType> cached = superTypesCache;
            if (cached == null) {
                List<DeclaredEhType> list = new ArrayList<>();
                for (TypeMirror t : ctx.types.directSupertypes(typeMirror())) {
                    if ((t instanceof DeclaredType dt) && !isJavaLangObject(dt)) {
                        list.add(new DeclaredEhType(dt, ctx).applyTypeBindings(typeBindings));
                    }
                }
                cached = list;
                superTypesCache = cached;
            }
            return cached;
        }

        private boolean isJavaLangObject(DeclaredType typeMirror) {
            return typeMirror.asElement().equals(ctx.commonTypes.object.element);
        }

        @Override
        public DeclaredEhType applyTypeBindings(Map<TypeVar, EhType> typeBindings) {
            DeclaredEhType replacedEnclosing =
                    enclosingType == null ? null : enclosingType.applyTypeBindings(typeBindings);
            List<EhType> replacements = null;
            for (int i = 0; i < typeArguments.size(); i++) {
                EhType typeArgument = typeArguments.get(i);
                EhType replacement = typeArgument.applyTypeBindings(typeBindings);
                if (!Objects.equals(replacement, typeArgument)) {
                    if (replacements == null) {
                        replacements = new ArrayList<>(typeArguments);
                    }
                    replacements.set(i, replacement);
                }
            }
            if (replacements == null && Objects.equals(replacedEnclosing, enclosingType)) {
                return this;
            }
            return new DeclaredEhType(
                    replacedEnclosing, element, replacements != null ? replacements : typeArguments, ctx);
        }

        public PrimitiveEhType unboxed() {
            return new PrimitiveEhType(ctx.types.unboxedType(typeMirror()), ctx);
        }

        public List<? extends Element> enclosedElements() {
            List<? extends Element> cached = enclosedElementsCache;
            if (cached == null) {
                cached = element.getEnclosedElements();
                enclosedElementsCache = cached;
            }
            return cached;
        }

        public List<InstantiatedMethod> ownMethods() {
            List<InstantiatedMethod> cached = ownMethodsCache;
            if (cached == null) {
                cached = new ArrayList<>();
                for (ExecutableElement method : ElementFilter.methodsIn(enclosedElements())) {
                    cached.add(ctx.generics.instantiateMethod(method, typeBindings));
                }
                ownMethodsCache = cached;
            }
            return cached;
        }
    }

    /** Required since {@link TypeVariable} and its corresponding element do not implement hashCode and equals? */
    @EqualsAndHashCode
    @ToString
    @Accessors(fluent = true)
    final class TypeVar implements EhType {
        @EqualsAndHashCode.Exclude
        @Getter
        private final TypeVariable typeMirror;

        @EqualsAndHashCode.Exclude
        private final JaggerContext ctx;

        @Getter
        private final Element owner;

        @Getter
        private final String name;

        private TypeVar(TypeVariable typeMirror, JaggerContext ctx) {
            this.typeMirror = typeMirror;
            this.owner = typeMirror.asElement().getEnclosingElement();
            this.name = typeMirror.asElement().getSimpleName().toString();
            this.ctx = ctx;
        }

        private static TypeVar of(TypeVariable typeMirror, JaggerContext ctx) {
            return new TypeVar(typeMirror, ctx);
        }

        private static TypeVar of(TypeParameterElement t, JaggerContext ctx) {
            return new TypeVar((TypeVariable) t.asType(), ctx);
        }

        @Override
        public TypeKind kind() {
            return TypeKind.TYPEVAR;
        }

        @Override
        public boolean isAssignableTo(EhType other) {
            return ctx.types.isAssignable(this.typeMirror(), other.typeMirror());
        }

        @Override
        public EhType erasure() {
            return ctx.commonTypes.object;
        }

        @Override
        public boolean canBeClassArg() {
            return false;
        }

        @Override
        public EhType applyTypeBindings(Map<TypeVar, EhType> typeBindings) {
            return typeBindings.getOrDefault(this, this);
        }
    }

    /** A primitive type. Primitives cannot contain type variables, so type bindings never change them. */
    @EqualsAndHashCode
    @ToString
    @Accessors(fluent = true)
    final class PrimitiveEhType implements EhType {
        @EqualsAndHashCode.Exclude
        @Getter
        private final PrimitiveType typeMirror;

        @EqualsAndHashCode.Exclude
        private final JaggerContext ctx;

        @Getter
        private final TypeKind kind;

        public PrimitiveEhType(PrimitiveType typeMirror, JaggerContext ctx) {
            this.typeMirror = typeMirror;
            this.kind = typeMirror.getKind();
            this.ctx = ctx;
        }

        public DeclaredEhType boxed() {
            return new DeclaredEhType(null, ctx.types.boxedClass(typeMirror), List.of(), ctx);
        }

        @Override
        public boolean isAssignableTo(EhType other) {
            return ctx.types.isAssignable(this.typeMirror(), other.typeMirror());
        }

        @Override
        public EhType erasure() {
            return this;
        }

        @Override
        public boolean canBeClassArg() {
            return true;
        }

        @Override
        public EhType applyTypeBindings(Map<TypeVar, EhType> typeBindings) {
            return this;
        }
    }

    /** An array type. Equality is based on the component type only. */
    @EqualsAndHashCode
    @ToString
    @Accessors(fluent = true)
    final class ArrayEhType implements EhType {
        @EqualsAndHashCode.Exclude
        @Nullable
        private volatile ArrayType typeMirror;

        @EqualsAndHashCode.Exclude
        private final JaggerContext ctx;

        @Getter
        private final EhType componentType;

        private ArrayEhType(ArrayType typeMirror, JaggerContext ctx) {
            this(EhType.from(typeMirror.getComponentType(), ctx), ctx);
            this.typeMirror = typeMirror;
        }

        private ArrayEhType(EhType componentType, JaggerContext ctx) {
            this.componentType = componentType;
            this.ctx = ctx;
        }

        @Override
        @Nonnull
        public TypeMirror typeMirror() {
            ArrayType local = typeMirror;
            if (local == null) {
                local = ctx.types.getArrayType(componentType.typeMirror());
                typeMirror = local;
            }
            return local;
        }

        @Override
        public TypeKind kind() {
            return TypeKind.ARRAY;
        }

        @Override
        public boolean isAssignableTo(EhType other) {
            return ctx.types.isAssignable(this.typeMirror(), other.typeMirror());
        }

        @Override
        public EhType erasure() {
            return new ArrayEhType(componentType.erasure(), ctx);
        }

        @Override
        public boolean canBeClassArg() {
            return componentType.canBeClassArg();
        }

        @Override
        public EhType applyTypeBindings(Map<TypeVar, EhType> typeBindings) {
            EhType replacedComponent = componentType.applyTypeBindings(typeBindings);
            if (Objects.equals(replacedComponent, componentType)) {
                return this;
            }
            return new ArrayEhType(replacedComponent, ctx);
        }
    }

    /**
     * A wildcard type, e.g. {@code ?}, {@code ? extends Number}, or {@code ? super Integer}. Equality is based on the
     * bounds only.
     */
    @EqualsAndHashCode
    @ToString
    @Accessors(fluent = true)
    final class WildcardEhType implements EhType {
        @EqualsAndHashCode.Exclude
        @Nullable
        private volatile WildcardType typeMirror;

        @EqualsAndHashCode.Exclude
        private final JaggerContext ctx;

        /** The extends bound, or {@code null} for unbounded and {@code ? super} wildcards. */
        @Getter
        @Nullable
        private final EhType extendsBound;

        /** The super bound, or {@code null} for unbounded and {@code ? extends} wildcards. */
        @Getter
        @Nullable
        private final EhType superBound;

        private WildcardEhType(WildcardType typeMirror, JaggerContext ctx) {
            this(
                    typeMirror.getExtendsBound() == null ? null : EhType.from(typeMirror.getExtendsBound(), ctx),
                    typeMirror.getSuperBound() == null ? null : EhType.from(typeMirror.getSuperBound(), ctx),
                    ctx);
            this.typeMirror = typeMirror;
        }

        private WildcardEhType(@Nullable EhType extendsBound, @Nullable EhType superBound, JaggerContext ctx) {
            this.extendsBound = extendsBound;
            this.superBound = superBound;
            this.ctx = ctx;
        }

        @Override
        @Nonnull
        public TypeMirror typeMirror() {
            WildcardType local = typeMirror;
            if (local == null) {
                local = ctx.types.getWildcardType(
                        extendsBound == null ? null : extendsBound.typeMirror(),
                        superBound == null ? null : superBound.typeMirror());
                typeMirror = local;
            }
            return local;
        }

        @Override
        public TypeKind kind() {
            return TypeKind.WILDCARD;
        }

        @Override
        public boolean isAssignableTo(EhType other) {
            return ctx.types.isAssignable(this.typeMirror(), other.typeMirror());
        }

        @Override
        public EhType erasure() {
            return EhType.from(ctx.types.erasure(typeMirror()), ctx);
        }

        @Override
        public boolean canBeClassArg() {
            return false;
        }

        @Override
        public EhType applyTypeBindings(Map<TypeVar, EhType> typeBindings) {
            EhType replacedExtends = extendsBound == null ? null : extendsBound.applyTypeBindings(typeBindings);
            EhType replacedSuper = superBound == null ? null : superBound.applyTypeBindings(typeBindings);
            if (Objects.equals(replacedExtends, extendsBound) && Objects.equals(replacedSuper, superBound)) {
                return this;
            }
            return new WildcardEhType(replacedExtends, replacedSuper, ctx);
        }
    }

    record ErrorEhType(TypeMirror typeMirror) implements EhType {
        @Override
        public TypeKind kind() {
            return TypeKind.ERROR;
        }

        @Override
        public boolean isAssignableTo(EhType other) {
            return false;
        }

        @Override
        public EhType erasure() {
            return this;
        }

        @Override
        public boolean canBeClassArg() {
            return false;
        }

        @Override
        public EhType applyTypeBindings(Map<TypeVar, EhType> typeBindings) {
            return this;
        }
    }

    record VoidEhType(TypeMirror typeMirror) implements EhType {
        @Override
        public TypeKind kind() {
            return TypeKind.VOID;
        }

        @Override
        public boolean isAssignableTo(EhType other) {
            return false;
        }

        @Override
        public EhType erasure() {
            return this;
        }

        @Override
        public boolean canBeClassArg() {
            return false;
        }

        @Override
        public EhType applyTypeBindings(Map<TypeVar, EhType> typeBindings) {
            return this;
        }
    }
}
