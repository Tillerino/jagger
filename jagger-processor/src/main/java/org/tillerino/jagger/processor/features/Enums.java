package org.tillerino.jagger.processor.features;

import static org.tillerino.jagger.processor.util.Code.c;
import static org.tillerino.jagger.processor.util.Expr.e;

import com.squareup.javapoet.ClassName;
import com.squareup.javapoet.FieldSpec;
import com.squareup.javapoet.FieldSpec.Builder;
import com.squareup.javapoet.ParameterizedTypeName;
import com.squareup.javapoet.TypeName;
import jakarta.annotation.Nullable;
import java.util.*;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.VariableElement;
import javax.lang.model.util.ElementFilter;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.exception.ContextedRuntimeException;
import org.tillerino.jagger.helpers.EnumHelper;
import org.tillerino.jagger.processor.GeneratedClass;
import org.tillerino.jagger.processor.JaggerContext;
import org.tillerino.jagger.processor.config.JacksonAnnotationsPlugin;
import org.tillerino.jagger.processor.features.Converters.Converter;
import org.tillerino.jagger.processor.util.Annotations;
import org.tillerino.jagger.processor.util.Code;
import org.tillerino.jagger.processor.util.Code.Flattened;
import org.tillerino.jagger.processor.util.EhType;
import org.tillerino.jagger.processor.util.EhType.DeclaredEhType;
import org.tillerino.jagger.processor.util.Expr;

public class Enums {
    protected JaggerContext ctx;

    public Enums(JaggerContext ctx) {
        this.ctx = ctx;
    }

    public static Code serializationCode(GeneratedClass generatedClass, DeclaredEhType enumType, Expr enumValue) {
        EnumValuesField enumField = generatedClass.getOrCreateEnumField(enumType);
        if (!enumField.explicitMappings().isEmpty()) {
            return c("$L.get($C)", enumField.serializedFormField(), enumValue);
        }

        return c("$C.name()", enumValue);
    }

    public static Code deserializationCode(GeneratedClass generatedClass, DeclaredEhType enumType, Expr key) {
        EnumValuesField enumField = generatedClass.getOrCreateEnumField(enumType);
        return c("$T.deserialize($L, $C)", EnumHelper.class, enumField.name(), key);
    }

    public EnumValuesField createEnumField(DeclaredEhType enumType, int nextIndex) {
        Converter valueFunction = ctx.creators.findJsonValueMethod(enumType);
        if (valueFunction != null && !valueFunction.externalType().equals(ctx.commonTypes.string)) {
            throw new ContextedRuntimeException("Enum not convertable to String");
        }

        Map<String, String> explicitMappings = getEnumConstantJsonPropertyNames(enumType);
        Map<String, List<String>> aliases = ctx.aliases.getEnumConstantJsonAliases(enumType);
        String enumName = StringUtils.uncapitalize(enumType.plainName());

        return new EnumValuesField(
                enumName + "$" + nextIndex + "$lookup",
                enumType,
                valueFunction,
                enumName + "$" + nextIndex + "$values",
                explicitMappings,
                aliases);
    }

    Map<String, String> getEnumConstantJsonPropertyNames(DeclaredEhType enumType) {
        Map<String, String> mappings = new LinkedHashMap<>();
        for (VariableElement constant : ElementFilter.fieldsIn(enumType.enclosedElements())) {
            if (constant.getKind() == ElementKind.ENUM_CONSTANT) {
                ctx.annotations
                        .findAnnotation(constant, JacksonAnnotationsPlugin.CFJA + ".JsonProperty")
                        .flatMap(ann -> ann.method("value", true))
                        .map(Annotations.AnnotationValueWrapper::asString)
                        .filter(s -> !s.isEmpty())
                        .ifPresent(customName ->
                                mappings.put(constant.getSimpleName().toString(), customName));
            }
        }
        return mappings;
    }

    public record EnumValuesField(
            String name,
            EhType type,
            @Nullable Converter outputConverter,
            String serializedFormField,
            Map<String, String> explicitMappings,
            Map<String, List<String>> aliases) {
        public List<Builder> createFields() {
            // We only need the explicit mappings for serialization if we are using the default "name" method.
            // A custom value method will always override explicit mappings and will be called by the converter
            // mechanism.
            Map<String, String> mappings = outputConverter == null ? explicitMappings : Map.of();
            Expr valueLambda = outputConverter != null ? outputConverter.lambda() : e(null, "$T::$L", type, "name");

            Code values = valuePairs(mappings, type);

            Code aliases = aliasPairs(aliases(), type);

            Flattened deserInitializer = c(
                            "$T.deserializationMap($T.class, $C, $C, $C)",
                            EnumHelper.class,
                            type,
                            valueLambda,
                            values,
                            aliases)
                    .flatten();

            ParameterizedTypeName stringMapType =
                    ParameterizedTypeName.get(ClassName.get(Map.class), TypeName.get(String.class), type.javapoet());
            Builder deserField = FieldSpec.builder(stringMapType, name)
                    .initializer(deserInitializer.format(), deserInitializer.args());

            if (mappings.isEmpty()) {
                return List.of(deserField);
            }

            Flattened serInit = c("$T.serializationMap($T.class, $C, $C)", EnumHelper.class, type, valueLambda, values)
                    .flatten();

            ParameterizedTypeName enumMapType = ParameterizedTypeName.get(
                    ClassName.get(EnumMap.class), type.javapoet(), TypeName.get(String.class));
            Builder serField = FieldSpec.builder(enumMapType, serializedFormField);
            serField.initializer(serInit.format(), serInit.args());

            return List.of(deserField, serField);
        }

        private static Code valuePairs(Map<String, String> explicitMappings, EhType type) {
            List<Code> valuePairs = explicitMappings.entrySet().stream()
                    .map(e -> c("\t$T.$L, $S", type, e.getKey(), e.getValue()))
                    .toList();

            return Code.join(valuePairs, ",\n", "new Object[] {\n", "}");
        }

        private static Code aliasPairs(Map<String, List<String>> aliasesByConstant, EhType type) {
            List<Code> valuePairs = aliasesByConstant.entrySet().stream()
                    .map(e -> {
                        Code aliases = Code.join(
                                e.getValue().stream().map(a -> c("$S", a)).toList(), ",");
                        return c("\t$T.$L, $C", type, e.getKey(), aliases);
                    })
                    .toList();

            return Code.join(valuePairs, ",\n", "new Object[] {\n", "}");
        }
    }
}
