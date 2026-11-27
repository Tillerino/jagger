package org.tillerino.jagger.processor.features;

import static java.util.Optional.of;
import static org.tillerino.jagger.processor.util.Code.c;
import static org.tillerino.jagger.processor.util.Expr.e;

import jakarta.annotation.Nullable;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import javax.lang.model.element.*;
import javax.lang.model.util.ElementFilter;
import org.tillerino.jagger.processor.GeneratedClass;
import org.tillerino.jagger.processor.JaggerContext;
import org.tillerino.jagger.processor.JaggerPrototype;
import org.tillerino.jagger.processor.config.AnyConfig;
import org.tillerino.jagger.processor.config.ConfigProperty.LocationKind;
import org.tillerino.jagger.processor.features.Delegation.Delegatee;
import org.tillerino.jagger.processor.util.*;
import org.tillerino.jagger.processor.util.EhType.ArrayEhType;
import org.tillerino.jagger.processor.util.EhType.DeclaredEhType;
import org.tillerino.jagger.processor.util.EhType.TypeVar;
import org.tillerino.jagger.processor.util.Expr.TypedVariable;

public class Generics {
    protected final JaggerContext ctx;

    public Generics(JaggerContext ctx) {
        this.ctx = ctx;
    }

    public InstantiatedVariable applyTypeBindings(InstantiatedVariable v, Map<TypeVar, EhType> bindings) {
        return new InstantiatedVariable(
                v.elem(), v.type().applyTypeBindings(bindings), v.name(), v.config(), new AtomicReference<>(), v.ctx());
    }

    public List<InstantiatedVariable> applyTypeBindingsToAll(
            List<InstantiatedVariable> v, Map<TypeVar, EhType> bindings) {
        return v.stream().map(p -> applyTypeBindings(p, bindings)).toList();
    }

    public InstantiatedMethod applyTypeBindings(
            InstantiatedMethod instantiatedMethod, Map<TypeVar, EhType> typeBindings) {
        List<InstantiatedVariable> newParameters =
                applyTypeBindingsToAll(instantiatedMethod.parameters(), typeBindings);
        EhType newReturnType = instantiatedMethod.returnType().applyTypeBindings(typeBindings);
        Set<TypeVar> methodTypeVars = new LinkedHashSet<>(instantiatedMethod.freeTypeVars());
        methodTypeVars.removeAll(typeBindings.keySet());
        return new InstantiatedMethod(
                instantiatedMethod.name(),
                newReturnType,
                newParameters,
                instantiatedMethod.element(),
                Collections.unmodifiableSet(methodTypeVars),
                instantiatedMethod.config(),
                ctx);
    }

    public List<InstantiatedMethod> instantiateMethods(EhType tm, @Nullable LocationKind locationKind) {
        if (!(tm instanceof DeclaredEhType d)) {
            return List.of();
        }
        // TODO: do this eagerly, since it is probably not too cheap
        List<InstantiatedMethod> methods = new ArrayList<>();
        Map<TypeVar, EhType> typeVariableMapping = d.typeBindings();
        for (ExecutableElement method : ElementFilter.methodsIn(d.element().getEnclosedElements())) {
            methods.add(instantiateMethod(method, typeVariableMapping, locationKind));
        }
        return methods;
    }

    public List<InstantiatedMethod> instantiateAllMethodsFromTypeHierarchy(
            EhType tm, @Nullable LocationKind locationKind) {
        if (!(tm instanceof DeclaredEhType d)) {
            return List.of();
        }
        List<InstantiatedMethod> methods = new ArrayList<>();
        // also organize by name to prevent guaranteed quadratic override checking
        Map<String, List<InstantiatedMethod>> methodsByName = new LinkedHashMap<>();
        Polymorphism.typeHierarchyBfs(d, supertype -> {
            Map<TypeVar, EhType> typeBindings = supertype.typeBindings();
            methodLoop:
            for (ExecutableElement method :
                    ElementFilter.methodsIn(supertype.element().getEnclosedElements())) {
                InstantiatedMethod e = instantiateMethod(method, typeBindings, locationKind);
                List<InstantiatedMethod> methodsWithSameName =
                        methodsByName.computeIfAbsent(e.name(), __ -> new ArrayList<>());
                for (InstantiatedMethod potentialOverride : methodsWithSameName) {
                    if (potentialOverride.overrides(e)) {
                        continue methodLoop;
                    }
                }
                methods.add(e);
                methodsWithSameName.add(e);
            }
            return Optional.empty();
        });
        return methods;
    }

    public InstantiatedMethod instantiateMethod(
            ExecutableElement methodElement, Map<TypeVar, EhType> typeBindings, @Nullable LocationKind locationKind) {
        List<InstantiatedVariable> parameters = new ArrayList<>();
        for (VariableElement p : methodElement.getParameters()) {
            EhType t = EhType.from(p.asType(), ctx);
            InstantiatedVariable instantiatedVariable = new InstantiatedVariable(
                    p,
                    t.applyTypeBindings(typeBindings),
                    p.getSimpleName().toString(),
                    AnyConfig.create(p, LocationKind.PROPERTY, ctx),
                    new AtomicReference<>(),
                    ctx);
            parameters.add(instantiatedVariable);
        }
        Set<TypeVar> declaredTypeVars = methodElement.getTypeParameters().stream()
                .map(tp -> EhType.TypeVar.of(tp, ctx))
                .collect(Collectors.toUnmodifiableSet());
        EhType t = EhType.from(methodElement.getReturnType(), ctx);
        return new InstantiatedMethod(
                methodElement.getSimpleName().toString(),
                t.applyTypeBindings(typeBindings),
                parameters,
                methodElement,
                declaredTypeVars,
                AnyConfig.create(methodElement, locationKind, ctx),
                ctx);
    }

    /**
     * Records type variables such that the candidate type is equal to the actual type.
     *
     * @param typeBindings is modified by the (recursive) call
     */
    public boolean typeBindingsSatisfyingEquality(
            EhType actualType,
            EhType candidateType,
            Map<TypeVar, EhType> typeBindings,
            Set<TypeVar> freeTypeVariables,
            boolean assignPrimitives) {
        if (actualType.equals(candidateType)) {
            return true;
        }
        if ((actualType instanceof DeclaredEhType actualDeclared)
                && (candidateType instanceof DeclaredEhType candidateDeclared)) {
            // compare raw type
            if (!actualDeclared.element().equals(candidateDeclared.element())) {
                return false;
            }

            if (actualDeclared.typeArguments().isEmpty()
                    || candidateDeclared.typeArguments().isEmpty()) {
                // if either is raw
                return true;
            }

            for (int i = 0; i < actualDeclared.typeArguments().size(); i++) {
                if (!typeBindingsSatisfyingEquality(
                        actualDeclared.typeArguments().get(i),
                        candidateDeclared.typeArguments().get(i),
                        typeBindings,
                        freeTypeVariables,
                        false)) {
                    return false;
                }
            }
            return true;
        }
        if ((actualType instanceof ArrayEhType actualArray) && (candidateType instanceof ArrayEhType candidateArray)) {
            return typeBindingsSatisfyingEquality(
                    actualArray.componentType(),
                    candidateArray.componentType(),
                    typeBindings,
                    freeTypeVariables,
                    assignPrimitives);
        }
        if (candidateType instanceof TypeVar candidateVar) {
            if (typeBindings.containsKey(candidateVar)) {
                return Objects.equals(typeBindings.get(candidateVar), actualType);
            }
            if (!freeTypeVariables.contains(candidateVar)) {
                return false;
            }
            if (actualType.kind().isPrimitive() && !assignPrimitives) {
                return false;
            }
            typeBindings.put(candidateVar, actualType);
            return true;
        }
        return false;
    }

    public Optional<Expr> getOrCreateLambda(
            JaggerPrototype caller,
            GeneratedClass callingClass,
            EhType targetType,
            Delegatee delegatee,
            Set<String> avn) {
        return isFunctionalInterface(targetType)
                .flatMap(fi -> instantiateFunctionalInterface(caller, callingClass, fi, delegatee, avn));
    }

    Optional<FunctionalInterface> isFunctionalInterface(EhType functionalInterface) {
        if (!(functionalInterface instanceof DeclaredEhType d)) {
            return Optional.empty();
        }

        if (!d.element().getKind().isInterface()) {
            return Optional.empty();
        }

        List<InstantiatedMethod> methods = ctx.generics.instantiateMethods(functionalInterface, LocationKind.PROTOTYPE);

        return methods.size() == 1
                ? Optional.of(new FunctionalInterface(functionalInterface, methods.get(0)))
                : Optional.empty();
    }

    private Optional<Expr> instantiateFunctionalInterface(
            JaggerPrototype caller,
            GeneratedClass callingClass,
            FunctionalInterface functionalInterface,
            Delegatee delegatee,
            Set<String> avn) {
        InstantiatedMethod targetMethod = functionalInterface.method;

        return createMethodReference(functionalInterface.type, targetMethod, delegatee)
                .or(() -> createLambda(functionalInterface.type, targetMethod, caller, callingClass, delegatee, avn));
    }

    private Optional<Expr> createMethodReference(
            EhType functionalInterface, InstantiatedMethod singleMethod, Delegatee callee) {
        if (!callee.method().hasSameSignature(singleMethod)) {
            return Optional.empty();
        }

        return Optional.of(e(
                functionalInterface,
                "$C::$L",
                callee.fieldOrParameter(),
                callee.method().name()));
    }

    private Optional<Expr> createLambda(
            EhType functionalInterface,
            InstantiatedMethod singleMethod,
            JaggerPrototype caller,
            GeneratedClass callingClass,
            Delegatee callee,
            Set<String> avoidVariableNames) {
        // copy since this is modified by us and passed on
        avoidVariableNames = new HashSet<>(avoidVariableNames);
        List<TypedVariable> lambdaVars = getFreshLambdaVars(singleMethod, avoidVariableNames);

        Code argsDecl = c("($C)", Code.join(lambdaVars, ", "));
        List<Expr> arguments = new ArrayList<>();
        for (InstantiatedVariable parameter : callee.method().parameters()) {
            Optional<Expr> argument =
                    ctx.delegation.findArgument(caller, callingClass, lambdaVars, parameter, avoidVariableNames);
            if (argument.isEmpty()) {
                return Optional.empty();
            }
            arguments.add(argument.get());
        }
        Code argsVals = Code.join(arguments, ", ");

        return Optional.of(e(
                functionalInterface,
                "$C -> $C.$L($C)",
                argsDecl,
                callee.fieldOrParameter(),
                callee.method().name(),
                argsVals));
    }

    private static List<TypedVariable> getFreshLambdaVars(
            InstantiatedMethod singleMethod, Set<String> avoidVariableNames) {
        List<TypedVariable> lambdaVars = new ArrayList<>();
        for (InstantiatedVariable parameter : singleMethod.parameters()) {
            if (avoidVariableNames.add(parameter.name())) {
                lambdaVars.add(new TypedVariable(parameter.type(), parameter.name()));
                continue;
            }
            for (int i = 2; ; i++) {
                String name = parameter.name() + i;
                if (avoidVariableNames.add(name)) {
                    lambdaVars.add(new TypedVariable(parameter.type(), name));
                    break;
                }
            }
        }
        return lambdaVars;
    }

    /** Finds a parameter of type {@code Class<T>} on the method. */
    public Optional<Code> findClassParameter(InstantiatedMethod method, EhType t) {
        EhType classOfT = new DeclaredEhType(null, ctx.commonTypes.classElement, List.of(t), ctx);
        for (InstantiatedVariable parameter : method.parameters()) {
            if (parameter.type().equals(classOfT)) {
                return of(parameter);
            }
        }
        return Optional.empty();
    }

    record FunctionalInterface(EhType type, InstantiatedMethod method) {}
}
