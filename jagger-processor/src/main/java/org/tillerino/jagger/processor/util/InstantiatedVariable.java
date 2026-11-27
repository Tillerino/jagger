package org.tillerino.jagger.processor.util;

import java.util.concurrent.atomic.AtomicReference;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeMirror;
import org.tillerino.jagger.processor.JaggerBlueprint;
import org.tillerino.jagger.processor.JaggerContext;
import org.tillerino.jagger.processor.config.AnyConfig;
import org.tillerino.jagger.processor.util.Code.AnyVariable;

public record InstantiatedVariable(
        VariableElement elem,
        TypeMirror type,
        String name,
        AnyConfig config,
        AtomicReference<JaggerBlueprint> lazyBlueprint,
        JaggerContext ctx)
        implements AnyVariable {

    @Override
    public String toString() {
        return ShortName.of(type) + " " + name();
    }

    @Override
    public Flattened flatten() {
        return Flattened.of("$L", name);
    }

    @Override
    public Expr subst(Expr needle, Expr replacement) {
        return needle instanceof AnyVariable v && v.variableName().equals(name) ? replacement : this;
    }

    @Override
    public boolean isQuick() {
        return true;
    }

    @Override
    public String variableName() {
        return name;
    }

    public boolean isNullable() {
        return elem().getAnnotationMirrors().stream()
                .anyMatch(a -> a.getAnnotationType()
                        .asElement()
                        .getSimpleName()
                        .toString()
                        .equals("Nullable"));
    }

    public JaggerBlueprint blueprint() {
        if (lazyBlueprint.get() == null && type instanceof DeclaredType dt) {
            JaggerBlueprint blueprint = dt.getTypeArguments().isEmpty()
                    ? ctx.blueprint((TypeElement) dt.asElement())
                    : JaggerBlueprint.of(type, ctx);
            lazyBlueprint.set(blueprint);
        }
        return lazyBlueprint.get();
    }
}
