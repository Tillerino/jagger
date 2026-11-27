package org.tillerino.jagger.processor.databind;

import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import java.util.Objects;
import java.util.Optional;
import org.apache.commons.lang3.exception.ContextedRuntimeException;
import org.tillerino.jagger.processor.AbstractCodeGenerator;
import org.tillerino.jagger.processor.config.AnyConfig;
import org.tillerino.jagger.processor.config.ConfigProperty;
import org.tillerino.jagger.processor.databind.DatabindPrototypeDetector.DatabindPrototypeKind;
import org.tillerino.jagger.processor.ext.PrototypeKind.CodeGeneratorContext;
import org.tillerino.jagger.processor.util.Code;
import org.tillerino.jagger.processor.util.EhType;
import org.tillerino.jagger.processor.util.EhType.DeclaredEhType;
import org.tillerino.jagger.processor.util.InstantiatedVariable;

public abstract class AbstractCodeGeneratorStack<SELF extends AbstractCodeGeneratorStack<SELF>>
        extends AbstractCodeGenerator<SELF> {
    protected final EhType type;

    @Nullable
    protected final SELF parent;

    protected final boolean stackRelevantType;

    /** potential variable name */
    protected final String pvn;

    protected final AnyConfig config;

    protected final DatabindPrototypeKind kind;

    // for creating the root generator
    protected AbstractCodeGeneratorStack(CodeGeneratorContext generatorContext, EhType type) {
        super(generatorContext); // add method parameters to variables scope
        this.type = type;

        this.parent = null;
        this.stackRelevantType = true;
        this.pvn = "root";
        this.config = type instanceof DeclaredEhType dt
                ? AnyConfig.create(dt.element(), ConfigProperty.LocationKind.DTO, ctx)
                        .merge(prototype.config())
                : prototype.config();
        this.kind = (DatabindPrototypeKind) prototype.kind();
    }

    // for nesting generators
    protected AbstractCodeGeneratorStack(@Nonnull SELF parent, EhType type, String pvn, AnyConfig config) {
        super(parent);
        this.type = type;

        this.parent = parent;
        this.stackRelevantType = !parent.type.equals(type);
        this.pvn = Objects.requireNonNull(pvn);
        this.config = config;
        this.kind = parent.kind;
    }

    protected void detectSelfReferencingType() {
        if (stackRelevantType && parent != null && parent.stackContainsType(type)) {
            throw new ContextedRuntimeException(
                            "Self-referencing type detected. Define a separate method for this type.")
                    .addContextValue("type", type);
        }
    }

    boolean stackContainsType(EhType type) {
        if ((stackRelevantType || parent == null) && this.type.equals(type)) {
            return true;
        }
        if (parent != null) {
            return parent.stackContainsType(type);
        }
        return false;
    }

    int stackDepth() {
        return parent != null ? 1 + parent.stackDepth() : 1;
    }

    protected Optional<InstantiatedVariable> contextParameter() {
        for (InstantiatedVariable parameter : prototype.parameters()) {
            EhType targetContextType = ((DatabindPrototypeKind) prototype.kind()).contextType();
            if (parameter.type().isAssignableTo(targetContextType)) {
                return Optional.of(parameter);
            }
        }
        return Optional.empty();
    }

    void beginControlFlow(Branch branch, String s, Object... args) {
        switch (branch) {
            case IF -> beginControlFlow("if (" + s + ")", args);
            case ELSE_IF -> nextControlFlow("else if (" + s + ")", args);
        }
        ;
    }

    void beginControlFlow(Branch branch, Code condition) {
        switch (branch) {
            case IF -> beginControlFlow("if ($C)", condition);
            case ELSE_IF -> nextControlFlow("else if ($C)", condition);
        }
        ;
    }

    NullaryControlFlowScope lastBranch(Branch branch) {
        return switch (branch) {
            case IF -> new NullaryControlFlowScope(() -> {});
            case ELSE_IF -> nextControlFlow("else");
        };
    }

    protected enum StringKind {
        STRING,
        CHAR_ARRAY
    }

    protected enum BinaryKind {
        BYTE_ARRAY
    }

    protected enum Branch {
        IF,
        ELSE_IF,
        ;
    }

    public class NestedProperty {
        public final String canonicalName;
        public final String serializedName;
        public final AnyConfig config;
        public final SELF generator;

        NestedProperty(String canonicalName, String serializedName, AnyConfig config, SELF generator) {
            this.canonicalName = canonicalName;
            this.serializedName = serializedName;
            this.config = config;
            this.generator = generator;
        }
    }
}
