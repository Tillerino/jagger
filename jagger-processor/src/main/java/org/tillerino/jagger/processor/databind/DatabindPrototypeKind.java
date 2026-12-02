package org.tillerino.jagger.processor.databind;

import com.palantir.javapoet.CodeBlock;
import java.util.List;
import org.apache.commons.lang3.exception.ContextedRuntimeException;
import org.tillerino.jagger.processor.databind.DatabindPrototypeDetector.Direction;
import org.tillerino.jagger.processor.databind.impl.*;
import org.tillerino.jagger.processor.ext.PrototypeKind.TemplatablePrototypeKind;
import org.tillerino.jagger.processor.util.EhType;
import org.tillerino.jagger.processor.util.InstantiatedVariable;

public record DatabindPrototypeKind(
        Direction specialization, List<EhType> types, List<InstantiatedVariable> otherParameters, EhType contextType)
        implements TemplatablePrototypeKind {
    @Override
    public TemplatablePrototypeKind withTypes(List<EhType> newTypes) {
        return new DatabindPrototypeKind(specialization, newTypes, otherParameters, contextType);
    }

    @Override
    public String defaultMethodName() {
        return (specialization == Direction.INPUT ? "read" : "write")
                + types().get(0).plainName();
    }

    @Override
    public CodeBlock.Builder generateCode(CodeGeneratorContext context) {
        if (specialization == Direction.INPUT) {
            return switch (types().get(1).typeMirror().toString()) {
                case DatabindPrototypeDetector.JACKSON_JSON_PARSER ->
                    new JacksonJsonParserReaderGenerator(context).build();
                case DatabindPrototypeDetector.JACKSON2_JSON_PARSER ->
                    new Jackson2JsonParserReaderGenerator(context).build();
                case DatabindPrototypeDetector.GSON_JSON_READER -> new GsonJsonReaderReaderGenerator(context).build();
                case DatabindPrototypeDetector.FASTJSON_2_JSONREADER -> new Fastjson2ReaderGenerator(context).build();
                case DatabindPrototypeDetector.JAKARTA_JSON_PARSER -> new JakartaJsonParserGenerator(context).build();
                case DatabindPrototypeDetector.JAGGER_READER -> new JaggerReaderGenerator(context).build();
                default -> throw new ContextedRuntimeException("Unknown input type: " + types().get(1));
            };
        }

        return switch (types().get(1).typeMirror().toString()) {
            case DatabindPrototypeDetector.JACKSON_JSON_GENERATOR ->
                new JacksonJsonGeneratorWriterGenerator(context).build();
            case DatabindPrototypeDetector.JACKSON2_JSON_GENERATOR ->
                new Jackson2JsonGeneratorWriterGenerator(context).build();
            case DatabindPrototypeDetector.GSON_JSON_WRITER -> new GsonJsonWriterWriterGenerator(context).build();
            case DatabindPrototypeDetector.FASTJSON_2_JSONWRITER -> new Fastjson2WriterGenerator(context).build();
            case DatabindPrototypeDetector.JAKARTA_JSON_GENERATOR -> new JakartaJsonGeneratorGenerator(context).build();
            case DatabindPrototypeDetector.NANOJSON_JSON_WRITER -> new NanojsonWriterGenerator(context).build();
            case DatabindPrototypeDetector.JAGGER_WRITER -> new JaggerWriterGenerator(context).build();
            default -> throw new ContextedRuntimeException("Unknown output type: " + types().get(1));
        };
    }
}
