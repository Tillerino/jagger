package org.tillerino.jagger.processor.ext;

import static java.util.Arrays.asList;

import com.palantir.javapoet.CodeBlock;
import java.util.*;
import java.util.stream.Stream;
import org.tillerino.jagger.processor.GeneratedClass;
import org.tillerino.jagger.processor.JaggerContext;
import org.tillerino.jagger.processor.JaggerPrototype;
import org.tillerino.jagger.processor.config.AnyConfig;
import org.tillerino.jagger.processor.util.EhType;
import org.tillerino.jagger.processor.util.EhType.TypeVar;
import org.tillerino.jagger.processor.util.InstantiatedMethod;
import org.tillerino.jagger.processor.util.InstantiatedVariable;

/**
 * A light abstraction for code that can be generated.
 *
 * <p>Instances are detected by {@link PrototypeDetector}, turned into {@link JaggerPrototype}. Eventually, code will be
 * generated via {@link #generateCode(CodeGeneratorContext)}.
 *
 * <p>Code that is suitable for delegation or templating should implement {@link TemplatablePrototypeKind}.
 */
public interface PrototypeKind {
    /**
     * Generates the code for the detected prototype.
     *
     * @param context see {@link CodeGeneratorContext}
     * @return the body of the generated method
     */
    CodeBlock.Builder generateCode(CodeGeneratorContext context);

    /**
     * By default, code is only generated for unimplemented methods. If you want to generate decorators, use this
     *
     * @param config the resolved configuration for this prototype
     * @return true if code is generated even if there is a suitable super implementation
     */
    default boolean decorates(AnyConfig config) {
        return false;
    }

    /**
     * Indicates whether code should be generated for this prototype. Some prototypes represent existing methods that
     * are only used by the generator, for example converters and default values.
     *
     * @return true if code should be generated for this prototype
     */
    default boolean isGenerated() {
        return true;
    }

    static Optional<PrototypeKind> detect(
            List<EhType> externalTypes, InstantiatedMethod m, JaggerContext ctx, PrototypeKindInstantiator c) {
        for (EhType externalType : externalTypes) {
            if (externalType == null) {
                continue;
            }
            externalType = externalType.erasure();
            if (m.parametersContain(externalType)) {
                InstantiatedVariable externalParameter = m.parameterOfType(externalType);
                List<InstantiatedVariable> otherParameters = m.parametersExcept(externalType);
                return Optional.of(c.instantiate(externalType, externalParameter, otherParameters));
            }
        }
        return Optional.empty();
    }

    static List<EhType> nullableTypeList(EhType... nullableTypes) {
        return asList(nullableTypes);
    }

    interface TemplatablePrototypeKind extends PrototypeKind {
        /**
         * Optional. A Specialization that can be used in addition to the own class and {@link #types()} to match
         * prototypes. For example READ vs WRITE.
         *
         * @return compared via null-safe equals. If your prototype has no specialization, null is fine.
         */
        default Object specialization() {
            return null;
        }

        List<EhType> types();

        /**
         * Used to generate method names for templated prototypes.
         *
         * @return a unique name within a blueprint
         */
        String defaultMethodName();

        /** See {@link #withTypesPrefix(List)} */
        TemplatablePrototypeKind withTypes(List<EhType> newTypes);

        default boolean matches(TemplatablePrototypeKind other, MatchingOptions options) {
            if (!Objects.equals(specialization(), other.specialization()) || getClass() != other.getClass()) {
                return false;
            }
            for (int i = 0; i < types().size(); i++) {
                if (!options.ctx.generics.typeBindingsSatisfyingEquality(
                        other.types().get(i),
                        types().get(i),
                        options.typeBindings,
                        options.freeTypeVariables,
                        options.assignPrimitives)) {
                    return false;
                }
            }
            return true;
        }

        /** This is used to find delegates or instantiate templates. */
        default TemplatablePrototypeKind withTypesPrefix(List<EhType> replacement) {
            return withTypes(
                    Stream.concat(replacement.stream(), types().stream().skip(replacement.size()))
                            .toList());
        }

        record MatchingOptions(
                JaggerContext ctx,
                Map<TypeVar, EhType> typeBindings,
                Set<TypeVar> freeTypeVariables,
                boolean assignPrimitives) {}
    }

    interface PrototypeKindInstantiator {
        PrototypeKind instantiate(
                EhType externalBaseKind,
                InstantiatedVariable externalParameter,
                List<InstantiatedVariable> otherParameters);
    }

    /**
     * Everything that is available to the generated code.
     *
     * @param ctx The overall context of the annotation processor. This contains utility classes for generics,
     *     delegation, and many more.
     * @param prototype The method that is being generated.
     * @param generatedClass The class that will contain the generated code.
     */
    record CodeGeneratorContext(JaggerContext ctx, JaggerPrototype prototype, GeneratedClass generatedClass) {}
}
