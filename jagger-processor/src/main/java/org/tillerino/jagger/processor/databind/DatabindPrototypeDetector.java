package org.tillerino.jagger.processor.databind;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import javax.lang.model.type.TypeKind;
import org.tillerino.jagger.api.DeserializationContext;
import org.tillerino.jagger.api.SerializationContext;
import org.tillerino.jagger.processor.JaggerContext;
import org.tillerino.jagger.processor.ext.PrototypeDetector;
import org.tillerino.jagger.processor.ext.PrototypeKind;
import org.tillerino.jagger.processor.util.Annotations.AnnotationMirrorWrapper;
import org.tillerino.jagger.processor.util.EhType;
import org.tillerino.jagger.processor.util.InstantiatedMethod;

public class DatabindPrototypeDetector implements PrototypeDetector {
    static final String JACKSON_JSON_GENERATOR = "tools.jackson.core.JsonGenerator";
    static final String JACKSON_JSON_PARSER = "tools.jackson.core.JsonParser";

    static final String JACKSON2_JSON_GENERATOR = "com.fasterxml.jackson.core.JsonGenerator";
    static final String JACKSON2_JSON_PARSER = "com.fasterxml.jackson.core.JsonParser";

    static final String GSON_JSON_READER = "com.google.gson.stream.JsonReader";
    static final String GSON_JSON_WRITER = "com.google.gson.stream.JsonWriter";

    static final String FASTJSON_2_JSONREADER = "com.alibaba.fastjson2.JSONReader";
    static final String FASTJSON_2_JSONWRITER = "com.alibaba.fastjson2.JSONWriter";

    static final String JAKARTA_JSON_PARSER = "org.tillerino.jagger.helpers.JakartaJsonParserHelper.JsonParserWrapper";
    static final String JAKARTA_JSON_GENERATOR = "jakarta.json.stream.JsonGenerator";

    static final String NANOJSON_JSON_WRITER = "com.grack.nanojson.JsonAppendableWriter";

    static final String JAGGER_READER = "org.tillerino.jagger.api.JaggerReader";
    static final String JAGGER_WRITER = "org.tillerino.jagger.api.JaggerWriter";

    static final String JSON_INPUT = "org.tillerino.jagger.annotations.JsonInput";
    static final String JSON_OUTPUT = "org.tillerino.jagger.annotations.JsonOutput";

    private final JaggerContext ctx;

    public final EhType jacksonJsonGenerator;
    public final EhType jacksonJsonParser;

    public final EhType jackson2JsonGenerator;
    public final EhType jackson2JsonParser;

    public final EhType gsonJsonReader;
    public final EhType gsonJsonWriter;

    public final EhType fastjson2JsonReader;
    public final EhType fastjson2JsonWriter;

    public final EhType jakartaJsonParser;
    public final EhType jakartaJsonGenerator;

    public final EhType nanojsonJsonWriter;

    public final EhType jaggerReader;
    public final EhType jaggerWriter;

    public final EhType serializationContext;
    public final EhType deserializationContext;

    public DatabindPrototypeDetector(JaggerContext ctx) {
        this.ctx = ctx;

        jacksonJsonGenerator = ctx.commonTypes.nullableType(JACKSON_JSON_GENERATOR);
        jacksonJsonParser = ctx.commonTypes.nullableType(JACKSON_JSON_PARSER);

        jackson2JsonGenerator = ctx.commonTypes.nullableType(JACKSON2_JSON_GENERATOR);
        jackson2JsonParser = ctx.commonTypes.nullableType(JACKSON2_JSON_PARSER);

        gsonJsonReader = ctx.commonTypes.nullableType(GSON_JSON_READER);
        gsonJsonWriter = ctx.commonTypes.nullableType(GSON_JSON_WRITER);

        fastjson2JsonReader = ctx.commonTypes.nullableType(FASTJSON_2_JSONREADER);
        fastjson2JsonWriter = ctx.commonTypes.nullableType(FASTJSON_2_JSONWRITER);

        jakartaJsonParser = ctx.commonTypes.nullableType(JAKARTA_JSON_PARSER);
        jakartaJsonGenerator = ctx.commonTypes.nullableType(JAKARTA_JSON_GENERATOR);

        nanojsonJsonWriter = ctx.commonTypes.nullableType(NANOJSON_JSON_WRITER);

        jaggerReader = ctx.commonTypes.nullableType(JAGGER_READER);
        jaggerWriter = ctx.commonTypes.nullableType(JAGGER_WRITER);

        serializationContext = ctx.commonTypes.eh(SerializationContext.class);
        deserializationContext = ctx.commonTypes.eh(DeserializationContext.class);
    }

    @Override
    public Collection<String> supportedAnnotationTypes() {
        return Arrays.asList(JSON_INPUT, JSON_OUTPUT);
    }

    @Override
    public Optional<PrototypeKind> detect(InstantiatedMethod m, AnnotationMirrorWrapper annotation) {
        return detectJsonInput(m).or(() -> detectJsonOutput(m));
    }

    private Optional<PrototypeKind> detectJsonInput(InstantiatedMethod m) {
        if (m.findAnnotation(JSON_INPUT).isPresent()
                && m.returnType().kind() != TypeKind.VOID
                && !m.parameters().isEmpty()) {
            return PrototypeKind.detect(
                    PrototypeKind.nullableTypeList(
                            jacksonJsonParser,
                            jackson2JsonParser,
                            gsonJsonReader,
                            fastjson2JsonReader,
                            jakartaJsonParser,
                            jaggerReader),
                    m,
                    ctx,
                    (externalType, externalParameter, otherParameters) -> new DatabindPrototypeKind(
                            Direction.INPUT,
                            List.of(m.returnType(), externalType),
                            otherParameters,
                            deserializationContext));
        }
        return Optional.empty();
    }

    private Optional<PrototypeKind> detectJsonOutput(InstantiatedMethod m) {
        if (m.findAnnotation(JSON_OUTPUT).isPresent()
                && m.returnType().kind() == TypeKind.VOID
                && m.parameters().size() >= 2) {
            return PrototypeKind.detect(
                    PrototypeKind.nullableTypeList(
                            jacksonJsonGenerator,
                            jackson2JsonGenerator,
                            gsonJsonWriter,
                            fastjson2JsonWriter,
                            jakartaJsonGenerator,
                            nanojsonJsonWriter,
                            jaggerWriter),
                    m,
                    ctx,
                    (externalType, externalParameter, otherParameters) -> new DatabindPrototypeKind(
                            Direction.OUTPUT,
                            List.of(otherParameters.get(0).type(), externalType),
                            otherParameters.subList(1, otherParameters.size()),
                            serializationContext));
        }
        return Optional.empty();
    }

    enum Direction {
        INPUT,
        OUTPUT,
        ;
    }
}
