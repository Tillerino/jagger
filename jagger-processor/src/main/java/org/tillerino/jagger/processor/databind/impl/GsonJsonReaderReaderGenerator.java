package org.tillerino.jagger.processor.databind.impl;

import static org.tillerino.jagger.processor.util.Code.c;

import javax.lang.model.element.TypeElement;
import org.apache.commons.lang3.exception.ContextedRuntimeException;
import org.tillerino.jagger.helpers.GsonJsonReaderHelper;
import org.tillerino.jagger.processor.databind.AbstractReaderGenerator;
import org.tillerino.jagger.processor.ext.PrototypeKind.CodeGeneratorContext;
import org.tillerino.jagger.processor.util.Code;
import org.tillerino.jagger.processor.util.EhType;
import org.tillerino.jagger.processor.util.InstantiatedVariable;

public class GsonJsonReaderReaderGenerator extends AbstractReaderGenerator<GsonJsonReaderReaderGenerator> {
    private final InstantiatedVariable parserVariable;

    public GsonJsonReaderReaderGenerator(CodeGeneratorContext generatorContext) {
        super(generatorContext);
        parserVariable = prototype.method().parameterOfType(kind.types().get(1));
    }

    public GsonJsonReaderReaderGenerator(GsonJsonReaderReaderGenerator parent, Props props) {
        super(parent, props);
        this.parserVariable = parent.parserVariable;
    }

    @Override
    protected Code stringCaseCondition() {
        return c("$C.peek() == $T.STRING", parserVariable, jsonToken());
    }

    @Override
    protected Code numberCaseCondition() {
        return c("$C.peek() == $T.NUMBER", parserVariable, jsonToken());
    }

    @Override
    protected Code objectCaseCondition() {
        return c("$T.isBeginObject($C, true)", GsonJsonReaderHelper.class, parserVariable);
    }

    @Override
    protected Code arrayCaseCondition() {
        return c("$T.isBeginArray($C, true)", GsonJsonReaderHelper.class, parserVariable);
    }

    @Override
    protected Code booleanCaseCondition() {
        return c("$C.peek() == $T.BOOLEAN", parserVariable, jsonToken());
    }

    @Override
    protected Code memberCaseCondition() {
        return c("$C.peek() == $T.NAME", parserVariable, jsonToken());
    }

    @Override
    protected void initializeParser() {}

    @Override
    protected Code nullCaseCondition() {
        return c("$T.isNull($C, true)", GsonJsonReaderHelper.class, parserVariable);
    }

    private TypeElement jsonToken() {
        return ctx.elements.getTypeElement("com.google.gson.stream.JsonToken");
    }

    @Override
    protected void readPrimitive(EhType type) {
        record R(String cast, String method) {}
        R readMethod =
                switch (type.kind()) {
                    case BOOLEAN -> new R("", "nextBoolean");
                    case BYTE -> new R("(byte) ", "nextInt");
                    case SHORT -> new R("(short) ", "nextInt");
                    case INT -> new R("", "nextInt");
                    case LONG -> new R("", "nextLong");
                    case FLOAT -> new R("(float) ", "nextDouble");
                    case DOUBLE -> new R("", "nextDouble");
                    default -> throw new ContextedRuntimeException(type.kind().toString());
                };
        addStatement(lhs.assign("$L$C.$L()", readMethod.cast, parserVariable, readMethod.method));
    }

    @Override
    protected void readString(StringKind stringKind) {
        String conversion =
                switch (stringKind) {
                    case STRING -> "";
                    case CHAR_ARRAY -> ".toCharArray()";
                };
        addStatement(lhs.assign("$C.nextString()$L", parserVariable, conversion));
    }

    @Override
    protected void iterateOverFields() {
        beginControlFlow("while ($C.peek() != $T.END_OBJECT)", parserVariable, jsonToken());
    }

    @Override
    protected void skipValue() {
        addStatement("$C.skipValue()", parserVariable);
    }

    @Override
    protected void afterObject() {
        addStatement("$C.endObject()", parserVariable);
    }

    @Override
    protected void readMemberNameInIteration(String variableName) {
        addStatement("String $L = $C.nextName()", variableName, parserVariable);
    }

    @Override
    protected void readDiscriminator(String propertyName) {
        addStatement(
                lhs.assign("$T.readDiscriminator($S, $C)", GsonJsonReaderHelper.class, propertyName, parserVariable));
    }

    @Override
    protected void iterateOverElements() {
        beginControlFlow("while ($C.peek() != $T.END_ARRAY)", parserVariable, jsonToken());
    }

    @Override
    protected void afterArray() {
        addStatement("$C.endArray()", parserVariable);
    }

    @Override
    protected GsonJsonReaderReaderGenerator nest(Props props) {
        return new GsonJsonReaderReaderGenerator(this, props);
    }
}
