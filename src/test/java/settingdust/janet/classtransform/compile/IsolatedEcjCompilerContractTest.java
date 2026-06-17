package settingdust.janet.classtransform.compile;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class IsolatedEcjCompilerContractTest {
    @Test
    void facadeReflectionShapeIsLockedToJdkOnlyTypes() throws Exception {
        final Class<?> facade = Class.forName(IsolatedEcjCompilerContract.FACADE_CLASS_NAME);

        assertTrue(Modifier.isPublic(facade.getConstructor().getModifiers()));
        final Method compile = facade.getMethod(
            IsolatedEcjCompilerContract.COMPILE_METHOD_NAME,
            List.class,
            Map.class,
            List.class
        );

        assertFalse(Modifier.isStatic(compile.getModifiers()));
        assertEquals(Map.class, compile.getReturnType());
    }

    @Test
    void sourceUnitsRoundTripThroughReflectionSourceSchema() {
        final JavaSourceUnit source = new JavaSourceUnit(
            "example/Transformer.java",
            "package example; public final class Transformer {}"
        );

        final List<Map<String, Object>> items = IsolatedEcjCompilerContract.toSourceItems(Collections.singletonList(source));
        final Map<String, Object> item = items.get(0);

        assertEquals("example/Transformer.java", item.get(IsolatedEcjCompilerContract.SOURCE_FILE_NAME));
        assertEquals("package example; public final class Transformer {}", item.get(IsolatedEcjCompilerContract.SOURCE_SOURCE));
        assertEquals("example", item.get(IsolatedEcjCompilerContract.SOURCE_PACKAGE_NAME));
        assertEquals("Transformer", item.get(IsolatedEcjCompilerContract.SOURCE_MAIN_TYPE_NAME));

        final List<JavaSourceUnit> roundTripped = IsolatedEcjCompilerContract.toSourceUnits(items);
        assertEquals(source.getFileName(), roundTripped.get(0).getFileName());
        assertEquals(source.getSource(), roundTripped.get(0).getSource());
        assertEquals(source.getPackageName(), roundTripped.get(0).getPackageName());
        assertEquals(source.getMainTypeName(), roundTripped.get(0).getMainTypeName());
    }

    @Test
    void generatedBytesRoundTripThroughReflectionSchemaWithDefensiveCopies() {
        final byte[] bytes = new byte[]{1, 2, 3};
        final Map<String, byte[]> generated = IsolatedEcjCompilerContract.toGeneratedBytes(
            Collections.singletonList(new CompiledClass("example.Generated", bytes))
        );

        bytes[0] = 9;
        assertArrayEquals(new byte[]{1, 2, 3}, generated.get("example.Generated"));

        final List<CompiledClass> roundTripped = IsolatedEcjCompilerContract.toCompiledClasses(generated);
        assertEquals("example.Generated", roundTripped.get(0).getClassName());
        assertArrayEquals(new byte[]{1, 2, 3}, roundTripped.get(0).getBytes());
        assertNotSame(generated.get("example.Generated"), roundTripped.get(0).getBytes());
    }

    @Test
    void compilationResultsRoundTripThroughReflectionResultSchema() {
        final Map<String, byte[]> classBytes = new LinkedHashMap<String, byte[]>();
        classBytes.put("example.Generated", new byte[]{4, 5, 6});
        final EcjCompilationResult result = new EcjCompilationResult(
            classBytes,
            Arrays.asList(
                new EcjDiagnostic("example/Generated.java", 7, "warning text", false),
                new EcjDiagnostic("example/Broken.java", 8, "error text", true)
            )
        );

        final Map<String, Object> item = IsolatedEcjCompilerContract.toResultItem(result);

        assertEquals(Boolean.FALSE, item.get(IsolatedEcjCompilerContract.RESULT_SUCCESS));
        assertArrayEquals(new byte[]{4, 5, 6}, ((Map<String, byte[]>) item.get(IsolatedEcjCompilerContract.RESULT_CLASSES)).get("example.Generated"));
        final List<Map<String, Object>> diagnostics = (List<Map<String, Object>>) item.get(IsolatedEcjCompilerContract.RESULT_DIAGNOSTICS);
        assertEquals("example/Generated.java", diagnostics.get(0).get(IsolatedEcjCompilerContract.DIAGNOSTIC_SOURCE_PATH));
        assertEquals(Integer.valueOf(7), diagnostics.get(0).get(IsolatedEcjCompilerContract.DIAGNOSTIC_LINE));
        assertEquals("warning text", diagnostics.get(0).get(IsolatedEcjCompilerContract.DIAGNOSTIC_MESSAGE));
        assertEquals(Boolean.FALSE, diagnostics.get(0).get(IsolatedEcjCompilerContract.DIAGNOSTIC_ERROR));

        final EcjCompilationResult roundTripped = IsolatedEcjCompilerContract.toCompilationResult(item);
        assertFalse(roundTripped.isSuccess());
        assertArrayEquals(new byte[]{4, 5, 6}, roundTripped.getClassBytes().get("example.Generated"));
        assertEquals(2, roundTripped.getDiagnostics().size());
        assertEquals("error text", roundTripped.getDiagnostics().get(1).getMessage());
        assertTrue(roundTripped.getDiagnostics().get(1).isError());
    }
}
