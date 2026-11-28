package org.tillerino.jagger.processor;

import static org.tillerino.jagger.processor.util.Expr.e;

import com.palantir.javapoet.*;
import com.palantir.javapoet.FieldSpec.Builder;
import jakarta.annotation.Nullable;
import java.util.*;
import java.util.function.Consumer;
import java.util.stream.Stream;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.util.ElementFilter;
import org.apache.commons.lang3.StringUtils;
import org.tillerino.jagger.processor.config.AnyConfig;
import org.tillerino.jagger.processor.features.Enums.EnumValuesField;
import org.tillerino.jagger.processor.features.Verification.ForBlueprint;
import org.tillerino.jagger.processor.util.EhType;
import org.tillerino.jagger.processor.util.EhType.DeclaredEhType;
import org.tillerino.jagger.processor.util.Expr;
import org.tillerino.jagger.processor.util.Expr.TypedVariable;
import org.tillerino.jagger.processor.util.FullyQualifiedName.FullyQualifiedClassName.TopLevelClassName;

/** Keeps track of the delegate readers/writers that are collected while processing a blueprint. */
public class GeneratedClass {
    Map<String, DelegateeField> delegateeFields = new LinkedHashMap<>();
    Map<String, EnumValuesField> enumFields = new LinkedHashMap<>();
    Map<String, RequiredField> requiredFields = new LinkedHashMap<>();
    public final TypeSpec.Builder typeBuilder;
    /* Javapoet does not allow us reading back the fields, so we need to keep our own copy. Use addField instead of typeBuilder.addField! */
    public final List<FieldSpec> fieldSpecs = new ArrayList<>();
    public final List<Consumer<JavaFile.Builder>> fileBuilderMods = new ArrayList<>();
    private final JaggerContext ctx;
    public final JaggerBlueprint blueprint;
    public final ForBlueprint verificationForBlueprint;
    public boolean hasNoArgConstructor = true;

    public GeneratedClass(TypeSpec.Builder typeBuilder, JaggerContext ctx, JaggerBlueprint blueprint) {
        this.typeBuilder = typeBuilder;
        this.ctx = ctx;
        this.blueprint = blueprint;
        this.verificationForBlueprint = ctx.verification.startBlueprint(blueprint);
    }

    /**
     * Returns the field name for the given blueprint. If it does not exist yet, it is created.
     *
     * @param caller the blueprint which is currently being processed
     * @param callee the blueprint which is being called from caller
     * @return the field name
     */
    public Expr getOrCreateDelegateeField(JaggerBlueprint caller, JaggerBlueprint callee, boolean implAsType) {
        if (caller == callee) {
            return new TypedVariable(EhType.from(caller.typeElement, ctx), "this");
        }
        String fieldName =
                StringUtils.uncapitalize(callee.className.className()) + "$" + delegateeFields.size() + "$delegate";
        DelegateeField delegatee =
                new DelegateeField(fieldName, callee, implAsType, new PotentialProviderCall(fieldName));
        return delegateeFields.merge(
                        callee.className.importName(),
                        delegatee,
                        (x, y) -> x.implAsType ? x : new DelegateeField(x.name, x.blueprint, y.implAsType, x.access))
                .access;
    }

    public Expr getOrCreateUsedBlueprintWithTypeField(EhType targetType, AnyConfig config) {
        return getOrCreateUsedBlueprintWithTypeField(targetType, blueprint, config);
    }

    private Expr getOrCreateUsedBlueprintWithTypeField(
            EhType targetType, JaggerBlueprint calleeBlueprint, @Nullable AnyConfig config) {
        if (EhType.from(calleeBlueprint.typeElement, ctx).isAssignableTo(targetType)) {
            return getOrCreateDelegateeField(this.blueprint, calleeBlueprint, false); // TODO probably wrong
        }
        if (config == null) {
            return null;
        }
        for (JaggerBlueprint use : config.reversedUses()) {
            Expr found = getOrCreateUsedBlueprintWithTypeField(targetType, use, null);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    public EnumValuesField getOrCreateEnumField(DeclaredEhType enumType) {
        return enumFields.computeIfAbsent(
                enumType.typeMirror().toString(), __ -> ctx.enums.createEnumField(enumType, enumFields.size()));
    }

    public void buildFields(Map<JaggerBlueprint, GeneratedClass> others) {
        delegateeFields.values().forEach(value -> value.writeField(this, others));
        enumFields
                .values()
                .forEach(value -> value.createFields()
                        .forEach(f -> addField(f.addModifiers(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)
                                .build())));
        requiredFields.values().forEach(value -> value.writeField(this));
    }

    public Expr requiredField(EhType type) {
        String name = StringUtils.uncapitalize(type.plainName());
        requiredFields.computeIfAbsent(name, __ -> new RequiredField(name, type));
        return e(null, "this").field(type, name);
    }

    /**
     * @param others non-null if this should recurse. Each recursive call sets this to null, so recursion is at most one
     *     deep.
     * @return true if anything has changed -> to stop loop
     */
    public boolean propagateRequiresArgsForConstructor(Map<JaggerBlueprint, GeneratedClass> others) {
        if (!hasNoArgConstructor) {
            return false;
        }
        if (!requiredFields.isEmpty() || !blueprint.hasNoArgSuperConstructor()) {
            hasNoArgConstructor = false;
            return true;
        }
        for (DelegateeField delegateeField : delegateeFields.values()) {
            if (delegateeField.access.providerCall) {
                hasNoArgConstructor = false;
                return true;
            }
            if (!delegateeField.hasInitializer(others)) {
                hasNoArgConstructor = false;
                return true;
            }
        }
        return false;
    }

    public void addField(FieldSpec spec) {
        typeBuilder.addField(spec);
        fieldSpecs.add(spec);
    }

    public Stream<FieldSpec> uninitializedFields() {
        return fieldSpecs.stream()
                .filter(f -> f.modifiers().contains(Modifier.FINAL)
                        && f.initializer().isEmpty());
    }

    public WriteFileJob getJob() {
        JavaFile.Builder builder = JavaFile.builder(blueprint.className.packageName(), typeBuilder.build());
        fileBuilderMods.forEach(mod -> mod.accept(builder));
        return new WriteFileJob(builder.build(), blueprint.generatedClassName(), blueprint.typeElement);
    }

    public record WriteFileJob(JavaFile javaPoetFile, String filename, TypeElement source) {}

    @Override
    public String toString() {
        return blueprint.toString();
    }

    record DelegateeField(String name, JaggerBlueprint blueprint, boolean implAsType, PotentialProviderCall access) {
        private void writeField(GeneratedClass generatedClass, Map<JaggerBlueprint, GeneratedClass> others) {
            GeneratedClass other = others.get(blueprint);
            TopLevelClassName impl = this.blueprint().className.impl();
            ClassName implName = ClassName.get(impl.packageName(), impl.className());
            TypeName fieldType = implAsType && other != null
                    ? implName
                    : TypeName.get(this.blueprint().typeElement.asType());
            if (access.providerCall) {
                fieldType = blueprint.ctx.codeGeneration.providerType(fieldType, blueprint.config);
            }
            Builder builder = FieldSpec.builder(fieldType, this.name()).addModifiers(Modifier.FINAL);

            if (other != null) {
                if (other.hasNoArgConstructor) {
                    builder.initializer("new $T()", implName);
                }
            } else if (canInstantiate(EhType.from(blueprint.typeElement, blueprint.ctx))) {
                builder.initializer("new $T()", TypeName.get(blueprint.typeElement.asType()));
            }

            generatedClass.addField(builder.build());
        }

        private boolean hasInitializer(Map<JaggerBlueprint, GeneratedClass> others) {
            GeneratedClass other = others.get(blueprint);
            return other != null
                    ? other.hasNoArgConstructor
                    : canInstantiate(EhType.from(blueprint.typeElement, blueprint.ctx));
        }
    }

    private static boolean canInstantiate(EhType type) {
        if (!(type instanceof DeclaredEhType declaredType)) {
            return false;
        }
        TypeElement typeElement = declaredType.element();
        if (typeElement.getKind().isInterface() || typeElement.getModifiers().contains(Modifier.ABSTRACT)) {
            return false;
        }
        List<ExecutableElement> constructors = ElementFilter.constructorsIn(typeElement.getEnclosedElements());
        return constructors.isEmpty()
                || constructors.stream()
                        .anyMatch(c ->
                                c.getParameters().isEmpty() && !c.getModifiers().contains(Modifier.PRIVATE));
    }

    public record RequiredField(String name, EhType type) {
        private void writeField(GeneratedClass generatedClass) {
            FieldSpec.Builder field = FieldSpec.builder(type.javapoet(), name, Modifier.PRIVATE, Modifier.FINAL);
            generatedClass.addField(field.build());
        }
    }

    public void breakCircle(
            Set<JaggerBlueprint> mark, JaggerBlueprint start, Map<JaggerBlueprint, GeneratedClass> all) {
        if (!mark.add(blueprint)) {
            return;
        }
        for (DelegateeField field : delegateeFields.values()) {
            if (field.access.providerCall) {
                continue;
            }
            if (field.blueprint == start) {
                field.access.providerCall = true;
                field.access.literal = ctx.codeGeneration.callProvider(field.access.literal, blueprint.config);
            } else {
                GeneratedClass generatedClass = all.get(field.blueprint);
                if (generatedClass != null) {
                    generatedClass.breakCircle(mark, start, all);
                }
            }
        }
    }

    /**
     * This mutable class allows us to swap out a direct field access for a provider call to access a delegatee. We do
     * not want to go through method generation twice, so we generate methods with these placeholders. Once all methods
     * have been generated, we look for circles and break the circles with provider calls.
     */
    public static class PotentialProviderCall implements Expr {
        EhType type;
        String literal;
        boolean providerCall;

        public PotentialProviderCall(String literal) {
            this.literal = literal;
        }

        @Override
        public String toString() {
            return literal;
        }

        @Override
        public Flattened flatten() {
            return new Flattened("$L", new Object[] {this});
        }

        @Override
        public EhType type() {
            return type;
        }

        @Override
        public Expr subst(Expr needle, Expr replacement) {
            return this;
        }
    }
}
