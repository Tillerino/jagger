package org.tillerino.jagger.tests.base.features;

import static org.assertj.core.api.Assertions.assertThat;
import static org.tillerino.jagger.tests.CodeAssertions.assertThatImpl;

import com.github.javaparser.ast.nodeTypes.NodeWithSimpleName;
import com.github.javaparser.utils.CodeGenerationUtils;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.tillerino.jagger.tests.CodeAssertions.CompileUnitAssert;
import org.tillerino.jagger.tests.ReferenceTest;
import org.tillerino.jagger.tests.SerdeUtil;
import org.tillerino.jagger.tests.base.features.TemplatesSerde.CallsTemplatePrototypes;
import org.tillerino.jagger.tests.base.features.TemplatesSerde.ForeignAutoSerde.AutoTemplatesGoHereSerde;
import org.tillerino.jagger.tests.base.features.TemplatesSerde.ForeignAutoSerde.TriggersAutoTemplatesSerde;
import org.tillerino.jagger.tests.base.features.TemplatesSerde.MultipleTemplateAnnotationsAndOneCustom;
import org.tillerino.jagger.tests.base.features.TemplatesSerde.TemplatedSerde;
import org.tillerino.jagger.tests.base.features.TemplatesSerde.TemplatedTypesWithIdenticalSimpleNames;
import org.tillerino.jagger.tests.base.features.TemplatesSerde.UsesAutoTemplatesForGenericContainers;
import org.tillerino.jagger.tests.model.AnEnum;
import org.tillerino.jagger.tests.model.ScalarFieldsRecord;
import org.tillerino.jagger.tests.model.features.TemplatesModel.SimpleRecord;
import tools.jackson.core.type.TypeReference;

class TemplatesTest extends ReferenceTest {
    TemplatedSerde templatedSerde = SerdeUtil.impl(TemplatedSerde.class);

    @Test
    void templatesGenerateMethods() throws Exception {
        CompileUnitAssert assertThat = assertThatImpl(TemplatedSerde.class);
        assertThat.method("readPrimitiveDouble").hasAnnotation("@JsonInput");
        assertThat.method("writePrimitiveDouble").hasAnnotation("@JsonOutput");
        assertThat.method("readAnEnum").hasAnnotation("@JsonInput");
        assertThat.method("writeAnEnum").hasAnnotation("@JsonOutput");
        assertThat.method("readArrayOfPrimitiveDouble").hasAnnotation("@JsonInput");
        assertThat.method("writeArrayOfPrimitiveDouble").hasAnnotation("@JsonOutput");
        assertThat.method("readArrayOfAnEnum").hasAnnotation("@JsonInput").calls("readAnEnum");
        assertThat
                .method("writeArrayOfAnEnum")
                .hasAnnotation("@JsonOutput")
                .calls("writeGenericArray")
                .references("writeAnEnum");
    }

    @Test
    void canDelegateToAndReferenceTemplatedPrototypes() throws Exception {
        CompileUnitAssert assertThat = assertThatImpl(CallsTemplatePrototypes.class);
        assertThat.methods().hasSize(2); // nothing was added here that was declared on the referenced blueprint
        assertThat
                .method("readHasAnEnumArrayProperty")
                .calls("readArrayOfAnEnum")
                .calls("readArrayOfPrimitiveDouble");
        // AnEnum[] is written with the generic method instead of the template because the generic method is first.
        // Maybe pick the most specific option at some point?
        assertThat
                .method("writeHasAnEnumArrayProperty")
                .calls("writeGenericArray")
                .references("writeArrayOfPrimitiveDouble")
                .references("writeAnEnum");
    }

    @Test
    void multipleTemplateAnnotationsArePickedUp() throws Exception {
        CompileUnitAssert assertThat = assertThatImpl(MultipleTemplateAnnotationsAndOneCustom.class);
        assertThat
                .methods()
                .extracting(NodeWithSimpleName::getNameAsString)
                .containsExactly("writeAnEnumList", "writeAnEnum", "readAnEnum");
    }

    @Test
    void typesWithIdenticalSimpleNamesGetDistinctMethodNames() throws Exception {
        CompileUnitAssert assertThat = assertThatImpl(TemplatedTypesWithIdenticalSimpleNames.class);
        assertThat
                .methods()
                .extracting(NodeWithSimpleName::getNameAsString)
                .containsExactly("readSameName", "writeSameName", "readSameName2", "writeSameName2");
    }

    @Test
    void generatedClassesAreNotProcessedAgain() throws Exception {
        Path annotations = CodeGenerationUtils.mavenModuleRoot(TemplatesTest.class)
                .resolve("target/generated-sources/annotations");
        try (Stream<Path> paths = Files.walk(annotations)) {
            assertThat(paths.map(path -> path.getFileName().toString()))
                    .as("classes generated from generated classes")
                    .noneMatch(fileName -> fileName.endsWith("ImplImpl.java"));
        }
    }

    @Nested
    class AutoTemplatesForGenericContainers {
        @Test
        void delegatesToAutoTemplatesForGenericContainerComponents() throws Exception {
            CompileUnitAssert assertThat = assertThatImpl(UsesAutoTemplatesForGenericContainers.class);
            assertThat.method("writeSimpleRecords").calls("writeList").references("writeSimpleRecord");
            assertThat.method("readSimpleRecords").calls("readList").references("readSimpleRecord");
        }

        @Test
        void roundTrip() throws Exception {
            UsesAutoTemplatesForGenericContainers serde = SerdeUtil.impl(UsesAutoTemplatesForGenericContainers.class);
            outputUtils.roundTrip(
                    List.of(new SimpleRecord("first"), new SimpleRecord("second")),
                    serde::writeSimpleRecords,
                    serde::readSimpleRecords,
                    new TypeReference<List<SimpleRecord>>() {});
        }
    }

    @Nested
    class AutoTemplatesSerde {
        @Test
        void autoTemplateGeneratesMethodsOnDemand() throws Exception {
            CompileUnitAssert assertThat = assertThatImpl(TemplatesSerde.AutoTemplatesSerde.class);
            assertThat
                    .method("readScalarFieldsRecord")
                    .hasAnnotation("@JsonInput")
                    .calls("readString");
            assertThat
                    .method("writeScalarFieldsRecord")
                    .hasAnnotation("@JsonOutput")
                    .calls("writeString");
        }

        @Test
        void roundTrip() throws Exception {
            TemplatesSerde$AutoTemplatesSerdeImpl serde = new TemplatesSerde$AutoTemplatesSerdeImpl();
            outputUtils.roundTrip(
                    new ScalarFieldsRecord(
                            true,
                            (byte) 1,
                            (short) 2,
                            3,
                            4L,
                            'c',
                            1.0f,
                            2.0d,
                            true,
                            (byte) 1,
                            (short) 2,
                            3,
                            4L,
                            'c',
                            1.0f,
                            2.0d,
                            "test",
                            AnEnum.ANOTHER_VALUE),
                    serde::writeScalarFieldsRecord,
                    serde::readScalarFieldsRecord,
                    new TypeReference<ScalarFieldsRecord>() {});
        }

        @Test
        void autoTemplatesFromUsedBlueprintTrigger() throws Exception {
            assertThatImpl(AutoTemplatesGoHereSerde.class).method("writeString");
            assertThatImpl(TriggersAutoTemplatesSerde.class)
                    .method("writeSimpleRecord")
                    .bodyContains("autoTemplatesGoHereSerde$0$delegate.writeString");
        }

        @Test
        void allDelegatorsAreCalled() throws Exception {
            CompileUnitAssert assertThat = assertThatImpl(TemplatesSerde.AutoTemplatesSerde.class);
            assertThat
                    .method("writeScalarFieldsRecord")
                    .calls("writeBoolean")
                    .calls("writeByte")
                    .calls("writeShort")
                    .calls("writeInteger")
                    .calls("writeLong")
                    .calls("writeCharacter")
                    .calls("writeFloat")
                    .calls("writeDouble")
                    .calls("writeString")
                    .calls("writePrimitiveBoolean")
                    .calls("writePrimitiveByte")
                    .calls("writePrimitiveShort")
                    .calls("writePrimitiveInt")
                    .calls("writePrimitiveLong")
                    .calls("writePrimitiveChar")
                    .calls("writePrimitiveFloat")
                    .calls("writePrimitiveDouble")
                    .calls("writeAnEnum");
            assertThat
                    .method("readScalarFieldsRecord")
                    .calls("readBoolean")
                    .calls("readByte")
                    .calls("readShort")
                    .calls("readInteger")
                    .calls("readLong")
                    .calls("readCharacter")
                    .calls("readFloat")
                    .calls("readDouble")
                    .calls("readString")
                    .calls("readPrimitiveBoolean")
                    .calls("readPrimitiveByte")
                    .calls("readPrimitiveShort")
                    .calls("readPrimitiveInt")
                    .calls("readPrimitiveLong")
                    .calls("readPrimitiveChar")
                    .calls("readPrimitiveFloat")
                    .calls("readPrimitiveDouble")
                    .calls("readAnEnum");
        }
    }
}
