package org.tillerino.jagger.processor.jdbc;

import static org.tillerino.jagger.processor.config.AnyConfig.fromAccessorConsideringField;
import static org.tillerino.jagger.processor.features.PropertyName.resolvePropertyName;
import static org.tillerino.jagger.processor.util.Code.c;
import static org.tillerino.jagger.processor.util.Expr.e;

import com.squareup.javapoet.ClassName;
import com.squareup.javapoet.CodeBlock;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;
import javax.lang.model.element.ElementKind;
import javax.lang.model.type.TypeKind;
import javax.lang.model.util.ElementFilter;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.exception.ContextedRuntimeException;
import org.tillerino.jagger.helpers.jdbc.JdbcHelper;
import org.tillerino.jagger.helpers.jdbc.ResultSetIterator;
import org.tillerino.jagger.processor.config.AnyConfig;
import org.tillerino.jagger.processor.config.ConfigProperty.LocationKind;
import org.tillerino.jagger.processor.ext.PrototypeKind.CodeGeneratorContext;
import org.tillerino.jagger.processor.features.Creators.Creator;
import org.tillerino.jagger.processor.features.IgnoreProperty;
import org.tillerino.jagger.processor.jdbc.Jdbc.ParsedSql;
import org.tillerino.jagger.processor.util.Accessor.AccessorKind;
import org.tillerino.jagger.processor.util.Accessor.ElementAccessor;
import org.tillerino.jagger.processor.util.Code;
import org.tillerino.jagger.processor.util.EhType;
import org.tillerino.jagger.processor.util.EhType.DeclaredEhType;
import org.tillerino.jagger.processor.util.EhType.PrimitiveEhType;
import org.tillerino.jagger.processor.util.EhType.TypeVar;
import org.tillerino.jagger.processor.util.Expr;
import org.tillerino.jagger.processor.util.Expr.TypedVariable;
import org.tillerino.jagger.processor.util.InstantiatedMethod;
import org.tillerino.jagger.processor.util.InstantiatedVariable;

public class JdbcSelectGenerator extends AbstractJdbcGenerator<JdbcSelectGenerator> {

    public JdbcSelectGenerator(CodeGeneratorContext generatorContext) {
        super(generatorContext);
    }

    public CodeBlock.Builder build() {
        if (kind.types().get(1).equals(ctx.commonTypes.resultSet)) {
            return buildFromResultSet();
        }

        String sqlTemplate = config.resolveProperty(Jdbc.SQL_QUERY).value();

        if (sqlTemplate.isEmpty()) {
            AnyConfig dtoConfig = AnyConfig.create(
                    ((DeclaredEhType)
                                    ctx.commonTypes.unwrapContainer(kind.types().get(0)))
                            .element(),
                    LocationKind.DTO,
                    ctx);

            String quoteChar =
                    dtoConfig.merge(config).resolveProperty(Jdbc.QUOTE_CHAR).value();

            sqlTemplate = "SELECT * FROM %s%s%s"
                    .formatted(quoteChar, Jdbc.determineTableName(config, dtoConfig, "returned type"), quoteChar);
            code.add("// Generated: $L\n", sqlTemplate);
        }

        String whereClause = config.resolveProperty(Jdbc.WHERE_CLAUSE).value();
        if (!whereClause.isEmpty()) {
            sqlTemplate += " WHERE " + whereClause;
        }

        Jdbc.ParsedSql parsed =
                jdbc.parseTemplate(sqlTemplate, prototype.method()).addCommentIfPreprocessed(code);

        if (Objects.equals(
                kind.types().get(0).erasure(),
                ctx.commonTypes.type(Iterable.class).erasure())) {
            selectIterable(parsed, ctx.commonTypes.getComponentType(kind.types().get(0), Iterable.class));
            return code;
        } else if (kind.types().get(0).erasure().isAssignableTo(ctx.commonTypes.type(Iterator.class))) {
            selectIterator(parsed, ctx.commonTypes.getComponentType(kind.types().get(0), Iterator.class));
            return code;
        }

        tryPrepareStatement(parsed).withBody(psVar -> {
            setPreparedStatementProperties(parsed, psVar);

            int fetchSize = config.resolveProperty(Jdbc.FETCH_SIZE).value();
            if (fetchSize > 0) {
                addStatement("$C.setFetchSize($L)", psVar, fetchSize);
            }

            TypedVariable rsVar = createVariable(ctx.commonTypes.resultSet, "rs");
            addStatement("$T $C = $C.executeQuery()", ResultSet.class, rsVar, psVar);
            if (ctx.commonTypes.isIterableOrArray(kind.types().get(0))) {
                selectList(rsVar);
            } else if (kind.types().get(0).erasure().isAssignableTo(ctx.commonTypes.type(Optional.class))) {
                selectOptional(rsVar);
            } else {
                selectSingle(rsVar);
            }
        });
        return code;
    }

    private CodeBlock.Builder buildFromResultSet() {
        if (Objects.equals(
                kind.types().get(0).erasure(),
                ctx.commonTypes.type(Iterable.class).erasure())) {
            lambda(
                    c("return ()"),
                    () -> returnIterator(
                            ctx.commonTypes.getComponentType(kind.types().get(0), Iterable.class),
                            kind.jdbcVariable(),
                            e(ctx.commonTypes.preparedStatement, "null")),
                    c(";\n"));
            return code;
        }

        if (kind.types().get(0).erasure().isAssignableTo(ctx.commonTypes.type(Iterator.class))) {
            returnIterator(
                    ctx.commonTypes.getComponentType(kind.types().get(0), Iterator.class),
                    kind.jdbcVariable(),
                    e(ctx.commonTypes.preparedStatement, "null"));
            return code;
        }

        if (ctx.commonTypes.isIterableOrArray(kind.types().get(0))) {
            selectList(kind.jdbcVariable());
        } else if (kind.types().get(0).erasure().isAssignableTo(ctx.commonTypes.type(Optional.class))) {
            selectOptional(kind.jdbcVariable());
        } else {
            selectSingle(kind.jdbcVariable());
        }
        return code;
    }

    private void selectSingle(Expr rsVar) {
        throwIfNoResults(rsVar);
        Expr snippet = read(kind.types().get(0), rsVar);
        if (!(snippet instanceof TypedVariable)) {
            TypedVariable tv = createVariable(kind.types().get(0), "result");
            addStatement("$T $C = $C", kind.types().get(0), tv, snippet);
            snippet = tv;
        }
        throwIfMoreResults(rsVar);
        addStatement("return $C", snippet);
    }

    private void selectOptional(Expr rsVar) {
        beginControlFlow("if (!$C.next())", rsVar).withBody(() -> {
            addStatement("return $T.empty()", Optional.class);
        });
        EhType type = ctx.commonTypes.getComponentType(kind.types().get(0), Optional.class);
        Expr snippet = read(type, rsVar);
        throwIfMoreResults(rsVar);
        addStatement("return $T.of($C)", Optional.class, snippet);
    }

    private void selectList(Expr rsVar) {
        TypedVariable results = createVariable(kind.types().get(0), "results");
        addStatement("$T $C = new $T<>()", results.type(), results, ArrayList.class);
        EhType type = ctx.commonTypes.unwrapContainer(kind.types().get(0));
        beginControlFlow("while ($C.next())", rsVar).withBody(() -> {
            addStatement("$C.add($C)", results, read(type, rsVar));
        });
        addStatement("return $C", results);
    }

    private void selectIterator(ParsedSql parsed, EhType type) {
        TypedVariable psVar = prepareStatement(parsed);
        setPreparedStatementProperties(parsed, psVar);

        int fetchSize = config.resolveProperty(Jdbc.FETCH_SIZE).value();
        if (fetchSize > 0) {
            addStatement("$C.setFetchSize($L)", psVar, fetchSize);
        }

        TypedVariable rsVar = createVariable(ctx.commonTypes.resultSet, "rs");
        addStatement("$T $C = $C.executeQuery()", ResultSet.class, rsVar, psVar);
        returnIterator(type, rsVar, psVar);
    }

    private void returnIterator(EhType type, Expr rsVar, Expr psVar) {
        TypedVariable innerRsVar = createVariable(ctx.commonTypes.resultSet, "rs");
        lambda(
                c("return new $T<>($C, $C, $C", ResultSetIterator.class, rsVar, psVar, innerRsVar),
                () -> {
                    Expr read = read(type, innerRsVar);
                    addStatement("return $C", read);
                },
                c(");\n"));
    }

    private void selectIterable(ParsedSql parsed, EhType componentType) {
        lambda(
                c("return ()"),
                () -> {
                    TypedVariable e = createVariable(null, "e");
                    beginControlFlow("try");
                    selectIterator(parsed, componentType);
                    nextControlFlow(c("catch ($T $C)", SQLException.class, e))
                            .withBody(() -> addStatement(c(
                                    "throw new $T($C)",
                                    ClassName.get("org.tillerino.jagger.helpers.jdbc", "UncheckedSQLException"),
                                    e)));
                },
                c(";\n"));
    }

    private Expr read(EhType type, Expr rsVar) {
        InstantiatedMethod creator = findCreator(type);
        if (creator != null) {
            return fromCreator(type, creator, rsVar);
        }
        return fromWriteAccessors(type, rsVar);
    }

    private InstantiatedMethod findCreator(EhType type) {
        if (!(type instanceof DeclaredEhType dt)) {
            return null;
        }

        Optional<Creator.Properties> creatorOpt = ctx.creators.findPropertiesStyle(type);
        if (creatorOpt.isPresent()) {
            return creatorOpt.get().method();
        }

        if (dt.element().getKind() == ElementKind.RECORD) {
            Map<TypeVar, EhType> typeBindings = dt.typeBindings();
            return ctx.generics.instantiateMethod(
                    ElementFilter.constructorsIn(dt.element().getEnclosedElements())
                            .get(0),
                    typeBindings,
                    LocationKind.CREATOR);
        }

        return null;
    }

    private Expr fromCreator(EhType type, InstantiatedMethod creator, Expr rsVar) {
        List<? extends InstantiatedVariable> creatorParams = creator.parameters();

        List<Expr> values = new ArrayList<>();
        for (InstantiatedVariable param : creatorParams) {
            AnyConfig propertyConfig;
            if (creator.element().getKind() == ElementKind.CONSTRUCTOR
                    && creator.element().getEnclosingElement().getKind() == ElementKind.RECORD) {
                propertyConfig = AnyConfig.fromAccessorConsideringField(
                        new ElementAccessor(param.type(), param.elem(), AccessorKind.PARAMETER),
                        param.name(),
                        type,
                        param.name(),
                        ctx);
            } else {
                propertyConfig = param.config();
            }
            propertyConfig = propertyConfig.merge(config);

            String canonicalPropertyName = param.name();
            TypedVariable var = createVariable(param.type(), canonicalPropertyName);
            values.add(var);

            if (IgnoreProperty.isIgnoredForJdbc(propertyConfig)) {
                addStatement(
                        "$T $C = $C",
                        param.type(),
                        var,
                        ctx.defaultValues.getDefaultValue(
                                prototype, param.type(), propertyConfig, generatedClass, avoidVariableNames()));
                continue;
            }

            String propertyName = resolvePropertyName(propertyConfig, canonicalPropertyName);

            Code getter = getResultSetGetter(param.type(), propertyName, rsVar);
            Code write = c("$T $C = $C", param.type(), var, getter);
            if (param.type().kind().isPrimitive()) {
                write = c("$C; $T.throwOnNull($C, $S)", write, JdbcHelper.class, rsVar, propertyName);
            }
            addStatement(write);
        }

        return creator.callStatic(values);
    }

    private Expr fromWriteAccessors(EhType type, Expr rsVar) {
        TypedVariable resultVar = createVariable(type, "result");
        addStatement("$T $C = new $T()", type, resultVar, type);

        ctx.properties.listWriteAccessors(type).forEach((canonicalPropertyName, accessor) -> {
            AnyConfig propertyConfig = fromAccessorConsideringField(
                            accessor, accessor.name(), type, canonicalPropertyName, ctx)
                    .merge(config);
            if (IgnoreProperty.isIgnoredForJdbc(propertyConfig)) {
                return;
            }
            String propertyName = resolvePropertyName(propertyConfig, canonicalPropertyName);

            Expr getter = getResultSetGetter(accessor.type(), propertyName, rsVar);
            Code write = accessor.write(resultVar, getter);
            if (accessor.type().kind().isPrimitive()) {
                write = c("$C; $T.throwOnNull($C, $S)", write, JdbcHelper.class, rsVar, propertyName);
            }
            addStatement(write);
        });

        return new TypedVariable(type, resultVar.name());
    }

    private Expr getResultSetGetter(EhType type, String name, Expr rsVar) {
        if (type instanceof PrimitiveEhType) {
            String upper = StringUtils.capitalize(type.typeMirror().toString());
            return e(type, "$C.get$L($S)", rsVar, upper, name);
        }
        if (ctx.commonTypes.isBoxed(type)) {
            return e(type, "$C.getObject($S, $T.class)", rsVar, name, type);
        }
        if (type.kind() == TypeKind.ARRAY) {
            return e(type, "$C.getBytes($S)", rsVar, name);
        }

        String typeStr = type.typeMirror().toString();
        return switch (typeStr) {
            case "java.lang.String" -> e(type, "$C.getString($S)", rsVar, name);
            case "java.math.BigDecimal" -> e(type, "$C.getBigDecimal($S)", rsVar, name);
            case "java.sql.Date" -> e(type, "$C.getDate($S)", rsVar, name);
            case "java.sql.Time" -> e(type, "$C.getTime($S)", rsVar, name);
            case "java.sql.Timestamp" -> e(type, "$C.getTimestamp($S)", rsVar, name);
            default -> throw new ContextedRuntimeException("Unsupported type: " + typeStr);
        };
    }

    private void throwIfNoResults(Expr rsVar1) {
        beginControlFlow("if (!$C.next())", rsVar1).withBody(() -> {
            addStatement(
                    "throw new $T($S)",
                    ClassName.get("jakarta.persistence", "NoResultException"),
                    "The query did not return any results.");
        });
    }

    private void throwIfMoreResults(Expr rsVar) {
        beginControlFlow("if ($C.next())", rsVar).withBody(() -> {
            addStatement(
                    "throw new $T($S)",
                    ClassName.get("jakarta.persistence", "NonUniqueResultException"),
                    "The query returned more than one result.");
        });
    }
}
