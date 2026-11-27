package org.tillerino.jagger.processor.features;

import static org.tillerino.jagger.processor.util.Code.c;
import static org.tillerino.jagger.processor.util.Expr.e;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.apache.commons.lang3.exception.ContextedRuntimeException;
import org.tillerino.jagger.processor.JaggerContext;
import org.tillerino.jagger.processor.config.AnyConfig;
import org.tillerino.jagger.processor.config.AnyConfig.ResolvedProperty;
import org.tillerino.jagger.processor.config.ConfigProperty;
import org.tillerino.jagger.processor.config.ConfigProperty.InstantiatedProperty;
import org.tillerino.jagger.processor.config.ConfigProperty.LocationKind;
import org.tillerino.jagger.processor.config.ConfigProperty.PropagationKind;
import org.tillerino.jagger.processor.util.Accessor.ReadAccessor;
import org.tillerino.jagger.processor.util.Code;
import org.tillerino.jagger.processor.util.EhType;
import org.tillerino.jagger.processor.util.EhType.DeclaredEhType;
import org.tillerino.jagger.processor.util.Exceptions;
import org.tillerino.jagger.processor.util.Expr;
import org.tillerino.jagger.processor.util.InstantiatedVariable;

public class References {
    protected final JaggerContext ctx;

    public References(JaggerContext ctx) {
        this.ctx = ctx;
    }

    public static ConfigProperty<Config> REFERENCES = ConfigProperty.createConfigProperty(
            "REFERENCES",
            List.of(LocationKind.DTO),
            null,
            (strong, weak) -> new InstantiatedProperty<>(
                    strong.property(),
                    strong.locationKind(),
                    new Config(
                            strong.value().property().or(weak.value()::property),
                            strong.value().generator,
                            strong.value().resolver.or(weak.value()::resolver),
                            strong.value().scope.or(weak.value()::scope)),
                    "Merged " + strong.sourceLocation() + " and " + weak.sourceLocation()),
            PropagationKind.none());

    public Optional<Setup> resolveSetup(AnyConfig anyConfig, Optional<InstantiatedVariable> contextVariable) {
        ResolvedProperty<Config> configResolvedProperty = anyConfig.resolveProperty(REFERENCES);
        Config config = configResolvedProperty.value();
        if (config == null) {
            return Optional.empty();
        }
        if (!(config.generator instanceof DeclaredEhType dt)) {
            throw Exceptions.unexpected();
        }
        DeclaredEhType generatorTypeBindings =
                dt.fromHierarchy(ctx.elements.getTypeElement("com.fasterxml.jackson.annotation.ObjectIdGenerator"));
        if (generatorTypeBindings == null
                || generatorTypeBindings.typeArguments().isEmpty()) {
            throw Exceptions.unexpected();
        }
        EhType idType = generatorTypeBindings.typeArguments().get(0);
        InstantiatedVariable context = contextVariable.orElseThrow(() -> new ContextedRuntimeException(
                "Need context to use references. Declare a SerializerContext or DeserializerContext parameter."));

        return Optional.of(new Setup(
                config.property.orElse("@id"),
                config.generator,
                idType,
                config.resolver.orElseGet(() -> EhType.from(
                        ctx.elements
                                .getTypeElement("com.fasterxml.jackson.annotation.SimpleObjectIdResolver")
                                .asType(),
                        ctx)),
                config.resolver.orElseGet(() -> EhType.from(
                        ctx.elements.getTypeElement("java.lang.Object").asType(), ctx)),
                context));
    }

    public boolean isConfigured(AnyConfig anyConfig) {
        return anyConfig.resolveProperty(REFERENCES).value() != null;
    }

    public boolean isConfigured(EhType type) {
        if (type instanceof DeclaredEhType dt) {
            return isConfigured(AnyConfig.create(dt.element(), LocationKind.DTO, ctx));
        }
        return false;
    }

    public static ContextedRuntimeException converterConflict(EhType type) {
        return new ContextedRuntimeException(
                        "Combining references (e.g. @JsonIdentityInfo) with converters is not supported")
                .addContextValue("type", type);
    }

    public record Config(
            Optional<String> property, EhType generator, Optional<EhType> resolver, Optional<EhType> scope) {}

    public record Setup(
            String externalName, EhType generator, EhType idType, EhType resolver, EhType scope, Expr context) {
        public Code bindItem(Code idVar, Code objectVar) {
            return c(
                    "$C.bindItem($T.class, $T.class, $T::new, $C, $C)",
                    context,
                    resolver,
                    scope,
                    resolver,
                    idVar,
                    objectVar);
        }

        public Code resolveId(Code idVar) {
            return c("$C.resolveId($T.class, $T.class, $C)", context, resolver, scope, idVar);
        }

        public Code previouslyWritten(Code rhs) {
            return c("$C.previouslyWrittenId($C)", context, rhs);
        }

        public Optional<Expr> generateId(Expr rhs) {
            if (isPropertyBased()) {
                return Optional.empty();
            }
            return Optional.of(e(
                    idType,
                    "$C.generateId($T.class, $T.class, $T::new, $C)",
                    context,
                    generator,
                    scope,
                    generator,
                    rhs));
        }

        public Optional<Code> rememberId(Code rhs, Code property, String externalName) {
            if (!isPropertyBased() || !externalName.equals(this.externalName)) {
                return Optional.empty();
            }
            return Optional.of(c("$C.rememberId($C, $C)", context(), rhs, property));
        }

        public boolean isPropertyBased() {
            return generator
                    .typeMirror()
                    .toString()
                    .equals("com.fasterxml.jackson.annotation.ObjectIdGenerators.PropertyGenerator");
        }

        /**
         * For property-based references, put the ID property first so that self-references can be resolved while
         * reading. Other property orders are preserved.
         */
        public List<Properties.OutputProperty> sortProperties(List<Properties.OutputProperty> properties) {
            if (!isPropertyBased()) {
                return properties;
            }
            return properties.stream()
                    .sorted(Comparator.comparing(
                            (Properties.OutputProperty p) -> !p.externalName().equals(externalName)))
                    .toList();
        }

        public EhType finalIdType(EhType type, JaggerContext ctx) {
            if (!isPropertyBased()) {
                return idType;
            }
            return ctx.properties.listReadAccessors(type).entrySet().stream()
                    .flatMap(entry -> {
                        String canonicalName = entry.getKey();
                        ReadAccessor accessor = entry.getValue();
                        AnyConfig propertyConfig = AnyConfig.fromAccessorConsideringField(
                                accessor, accessor.name(), type, canonicalName, ctx);
                        String externalName = PropertyName.resolvePropertyName(propertyConfig, canonicalName);
                        if (!externalName.equals(externalName())) {
                            return Stream.empty();
                        }
                        return Stream.of(accessor.type());
                    })
                    .findFirst()
                    .orElseThrow(() -> new ContextedRuntimeException(
                            "Configured property-based ID but property not found: " + externalName()));
        }
    }
}
