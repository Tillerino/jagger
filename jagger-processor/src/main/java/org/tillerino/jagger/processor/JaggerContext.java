package org.tillerino.jagger.processor;

import static org.tillerino.jagger.processor.util.Expr.e;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.*;
import java.util.function.Supplier;
import javax.annotation.processing.Messager;
import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import org.apache.commons.lang3.exception.ContextedRuntimeException;
import org.tillerino.jagger.processor.config.ConfigProperties;
import org.tillerino.jagger.processor.config.JaggerAnnotations;
import org.tillerino.jagger.processor.ext.BlueprintConfigurator;
import org.tillerino.jagger.processor.ext.PrototypeDetector;
import org.tillerino.jagger.processor.ext.PrototypeKind;
import org.tillerino.jagger.processor.features.*;
import org.tillerino.jagger.processor.features.Properties;
import org.tillerino.jagger.processor.util.*;
import org.tillerino.jagger.processor.util.Annotations.AnnotationMirrorWrapper;
import org.tillerino.jagger.processor.util.EhType.ArrayEhType;
import org.tillerino.jagger.processor.util.EhType.DeclaredEhType;
import org.tillerino.jagger.processor.util.EhType.PrimitiveEhType;

public class JaggerContext {
    public final Elements elements;
    public final Types types;
    public final Messager messager;

    public CommonTypes commonTypes;
    public Delegation delegation;
    public Generics generics;
    public Converters converters;
    public DefaultValues defaultValues;
    public Annotations annotations;
    public Verification verification;
    public Creators creators;
    public References references;
    public Properties properties;
    public Aliases aliases;
    public Enums enums;
    public CodeGeneration codeGeneration;
    public ConfigProperties configProperties;

    public final Map<EhType, JaggerBlueprint> blueprints = new LinkedHashMap<>();
    public final Map<String, PrototypeDetector> prototypeDetectors = new LinkedHashMap<>();
    public final Map<String, BlueprintConfigurator> blueprintConfigurators = new LinkedHashMap<>();

    public final Set<TypeElement> classesCompiledByUs = new LinkedHashSet<>();

    public final Map<EhType, EhType> typeCache = new LinkedHashMap<>();

    public JaggerContext(ProcessingEnvironment processingEnv) {
        elements = processingEnv.getElementUtils();
        types = processingEnv.getTypeUtils();
        messager = processingEnv.getMessager();

        commonTypes = new CommonTypes();
        delegation = new Delegation(this);
        generics = new Generics(this);
        annotations = new Annotations(this);
        converters = new Converters(this);
        defaultValues = new DefaultValues(this);
        verification = new Verification(this);
        creators = new Creators(this);
        references = new References(this);
        properties = new Properties(this);
        aliases = new Aliases(this);
        enums = new Enums(this);
        codeGeneration = new CodeGeneration(this);
        configProperties = new ConfigProperties(this);

        JaggerAnnotations.configureJaggerAnnotations(this);
    }

    /**
     * Registers a prototype detector. For each supported annotation type, later registrations overwrite earlier ones.
     */
    public void register(PrototypeDetector prototypeDetector) {
        for (String supportedAnnotationType : prototypeDetector.supportedAnnotationTypes()) {
            prototypeDetectors.put(supportedAnnotationType, prototypeDetector);
        }
    }

    /**
     * Registers a blueprint configurator. For each supported annotation type, later registrations overwrite earlier
     * ones.
     */
    public void register(BlueprintConfigurator blueprintConfigurator) {
        for (String supportedAnnotationType : blueprintConfigurator.supportedAnnotationTypes()) {
            blueprintConfigurators.put(supportedAnnotationType, blueprintConfigurator);
        }
    }

    public JaggerBlueprint blueprint(EhType element) {
        // cannot use computeIfAbsent because this can recurse
        JaggerBlueprint blueprint = blueprints.get(element);
        if (blueprint == null) {
            blueprints.put(element, blueprint = JaggerBlueprint.of(element, this));
        }
        return blueprint;
    }

    public Optional<PrototypeKind> detectPrototype(InstantiatedMethod m) {
        for (AnnotationMirror annotationMirror : m.element().getAnnotationMirrors()) {
            PrototypeDetector prototypeDetector =
                    prototypeDetectors.get(annotationMirror.getAnnotationType().toString());
            if (prototypeDetector == null) {
                continue;
            }
            Optional<PrototypeKind> detected =
                    prototypeDetector.detect(m, new AnnotationMirrorWrapper(annotationMirror, this));
            if (detected.isEmpty()) {
                throw new ContextedRuntimeException("Signature unknown. Please see @"
                                + ShortName.of(annotationMirror.getAnnotationType()) + " for hints.")
                        .addContextValue("Method signature", m);
            }
            return detected;
        }
        return Optional.empty();
    }

    public <T extends EhType> T internalize(T t) {
        EhType prev = typeCache.putIfAbsent(t, t);
        return (T) (prev != null ? prev : t);
    }

    public class CommonTypes {
        public final EhType string = eh(String.class);

        public final EhType boxedBoolean = eh(Boolean.class);
        public final EhType boxedByte = eh(Byte.class);
        public final EhType boxedShort = eh(Short.class);
        public final EhType boxedInt = eh(Integer.class);
        public final EhType boxedLong = eh(Long.class);
        public final EhType boxedFloat = eh(Float.class);
        public final EhType boxedDouble = eh(Double.class);
        public final EhType boxedChar = eh(Character.class);
        public final DeclaredEhType object = (DeclaredEhType) eh(Object.class);

        public final EhType primitiveBoolean = primitive(TypeKind.BOOLEAN);
        public final EhType primitiveInt = primitive(TypeKind.INT);

        public final TypeElement classElement = elements.getTypeElement(Class.class.getName());

        public final Set<EhType> boxedTypes =
                Set.of(boxedBoolean, boxedByte, boxedShort, boxedInt, boxedLong, boxedFloat, boxedDouble, boxedChar);

        public EhType connection = eh(Connection.class);

        public EhType preparedStatement = eh(PreparedStatement.class);

        public EhType resultSet = eh(ResultSet.class);

        public EhType supplier = eh(Supplier.class);

        public EhType eh(Class<?> cls) {
            return EhType.from(elements.getTypeElement(cls.getName()).asType(), JaggerContext.this);
        }

        private PrimitiveEhType primitive(TypeKind typeKind) {
            return new PrimitiveEhType(types.getPrimitiveType(typeKind), JaggerContext.this);
        }

        public EhType nullableType(String name) {
            TypeElement typeElement = elements.getTypeElement(name);
            if (typeElement == null) {
                return null;
            }
            return EhType.from(typeElement.asType(), JaggerContext.this);
        }

        public boolean isBoxed(EhType type) {
            return boxedTypes.contains(type);
        }

        public boolean isArrayOf(EhType type, TypeKind componentKind) {
            return (type instanceof ArrayEhType at) && at.componentType().kind() == componentKind;
        }

        public boolean isIterableOrArray(EhType type) {
            return type.erasure().isAssignableTo(type(Iterable.class)) || type.kind() == TypeKind.ARRAY;
        }

        public EhType getComponentType(EhType type, Class<?> parameterizedClass) {
            return type.fromHierarchy(elements.getTypeElement(parameterizedClass.getName()))
                    .typeArguments()
                    .get(0);
        }

        public EhType getArrayComponentType(EhType type) {
            return ((ArrayEhType) type).componentType();
        }

        public EhType unwrapContainer(EhType type) {
            if (type.kind() == TypeKind.ARRAY) {
                return getArrayComponentType(type);
            } else if (type.erasure().isAssignableTo(type(Iterable.class))) {
                return getComponentType(type, Iterable.class);
            } else {
                if (type.erasure().isAssignableTo(type(Optional.class))) {
                    return getComponentType(type, Optional.class);
                }
            }
            return type;
        }

        public EhType type(Class<?> cls) {
            return eh(cls);
        }

        public Expr getNullValueRaw(EhType type) {
            return switch (type.kind()) {
                case BOOLEAN -> e(type, "false");
                case BYTE, SHORT, INT, CHAR -> e(type, "0");
                case LONG -> e(type, "0L");
                case FLOAT -> e(type, "0.0f");
                case DOUBLE -> e(type, "0.0d");
                case ARRAY, DECLARED, TYPEVAR, WILDCARD, UNION, INTERSECTION -> e(type, "null");
                default -> throw Exceptions.unexpected();
            };
        }

        public Expr stringLiteral(String s) {
            return e(commonTypes.string, "$S", s);
        }
    }
}
