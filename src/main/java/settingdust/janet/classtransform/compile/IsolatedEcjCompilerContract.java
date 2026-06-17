package settingdust.janet.classtransform.compile;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class IsolatedEcjCompilerContract {
    public static final String FACADE_CLASS_NAME = "settingdust.janet.classtransform.compile.isolated.IsolatedEcjCompilerFacade";
    public static final String COMPILE_METHOD_NAME = "compile";

    public static final String SOURCE_FILE_NAME = "fileName";
    public static final String SOURCE_SOURCE = "source";
    public static final String SOURCE_PACKAGE_NAME = "packageName";
    public static final String SOURCE_MAIN_TYPE_NAME = "mainTypeName";

    public static final String RESULT_SUCCESS = "success";
    public static final String RESULT_CLASSES = "classes";
    public static final String RESULT_DIAGNOSTICS = "diagnostics";
    public static final String PLUGIN_CLASSPATH_JARS = "pluginClasspathJars";

    public static final String DIAGNOSTIC_SOURCE_PATH = "sourcePath";
    public static final String DIAGNOSTIC_LINE = "line";
    public static final String DIAGNOSTIC_MESSAGE = "message";
    public static final String DIAGNOSTIC_ERROR = "error";

    private IsolatedEcjCompilerContract() {
    }

    public static List<Map<String, Object>> toSourceItems(final List<JavaSourceUnit> sources) {
        final List<Map<String, Object>> items = new ArrayList<Map<String, Object>>();
        for (final JavaSourceUnit source : sources) {
            final Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put(SOURCE_FILE_NAME, source.getFileName());
            item.put(SOURCE_SOURCE, source.getSource());
            item.put(SOURCE_PACKAGE_NAME, source.getPackageName());
            item.put(SOURCE_MAIN_TYPE_NAME, source.getMainTypeName());
            items.add(Collections.unmodifiableMap(item));
        }
        return Collections.unmodifiableList(items);
    }

    public static List<JavaSourceUnit> toSourceUnits(final List<Map<String, Object>> items) {
        final List<JavaSourceUnit> sources = new ArrayList<JavaSourceUnit>();
        for (final Map<String, Object> item : items) {
            sources.add(new JavaSourceUnit(requiredString(item, SOURCE_FILE_NAME), requiredString(item, SOURCE_SOURCE)));
        }
        return Collections.unmodifiableList(sources);
    }

    public static Map<String, byte[]> toGeneratedBytes(final List<CompiledClass> generatedClasses) {
        final Map<String, byte[]> generatedBytes = new LinkedHashMap<String, byte[]>();
        for (final CompiledClass generatedClass : generatedClasses) {
            generatedBytes.put(generatedClass.getClassName(), generatedClass.getBytes());
        }
        return copyBytesMap(generatedBytes);
    }

    public static List<CompiledClass> toCompiledClasses(final Map<String, byte[]> generatedBytes) {
        final List<CompiledClass> classes = new ArrayList<CompiledClass>();
        for (final Map.Entry<String, byte[]> entry : generatedBytes.entrySet()) {
            classes.add(new CompiledClass(entry.getKey(), entry.getValue()));
        }
        return Collections.unmodifiableList(classes);
    }

    public static Map<String, Object> toResultItem(final EcjCompilationResult result) {
        final Map<String, Object> item = new LinkedHashMap<String, Object>();
        item.put(RESULT_SUCCESS, Boolean.valueOf(result.isSuccess()));
        item.put(RESULT_CLASSES, copyBytesMap(result.getClassBytes()));
        item.put(RESULT_DIAGNOSTICS, toDiagnosticItems(result.getDiagnostics()));
        return Collections.unmodifiableMap(item);
    }

    public static EcjCompilationResult toCompilationResult(final Map<String, Object> item) {
        return new EcjCompilationResult(
            castBytesMap(required(item, RESULT_CLASSES), RESULT_CLASSES),
            toDiagnostics(castMapList(required(item, RESULT_DIAGNOSTICS), RESULT_DIAGNOSTICS))
        );
    }

    public static List<Map<String, Object>> toDiagnosticItems(final List<EcjDiagnostic> diagnostics) {
        final List<Map<String, Object>> items = new ArrayList<Map<String, Object>>();
        for (final EcjDiagnostic diagnostic : diagnostics) {
            final Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put(DIAGNOSTIC_SOURCE_PATH, diagnostic.getSourcePath());
            item.put(DIAGNOSTIC_LINE, Integer.valueOf(diagnostic.getLine()));
            item.put(DIAGNOSTIC_MESSAGE, diagnostic.getMessage());
            item.put(DIAGNOSTIC_ERROR, Boolean.valueOf(diagnostic.isError()));
            items.add(Collections.unmodifiableMap(item));
        }
        return Collections.unmodifiableList(items);
    }

    public static List<EcjDiagnostic> toDiagnostics(final List<Map<String, Object>> items) {
        final List<EcjDiagnostic> diagnostics = new ArrayList<EcjDiagnostic>();
        for (final Map<String, Object> item : items) {
            diagnostics.add(new EcjDiagnostic(
                optionalString(item, DIAGNOSTIC_SOURCE_PATH),
                requiredInteger(item, DIAGNOSTIC_LINE).intValue(),
                requiredString(item, DIAGNOSTIC_MESSAGE),
                requiredBoolean(item, DIAGNOSTIC_ERROR).booleanValue()
            ));
        }
        return Collections.unmodifiableList(diagnostics);
    }

    public static Map<String, byte[]> copyBytes(final Map<String, byte[]> source) {
        return copyBytesMap(source);
    }

    private static Map<String, byte[]> copyBytesMap(final Map<String, byte[]> source) {
        final Map<String, byte[]> copy = new LinkedHashMap<String, byte[]>();
        for (final Map.Entry<String, byte[]> entry : source.entrySet()) {
            copy.put(entry.getKey(), entry.getValue().clone());
        }
        return Collections.unmodifiableMap(copy);
    }

    private static String optionalString(final Map<String, Object> item, final String key) {
        final Object value = item.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof String) {
            return (String) value;
        }
        throw new IllegalArgumentException(key + " must be a String");
    }

    private static String requiredString(final Map<String, Object> item, final String key) {
        final Object value = required(item, key);
        if (value instanceof String) {
            return (String) value;
        }
        throw new IllegalArgumentException(key + " must be a String");
    }

    private static Integer requiredInteger(final Map<String, Object> item, final String key) {
        final Object value = required(item, key);
        if (value instanceof Integer) {
            return (Integer) value;
        }
        throw new IllegalArgumentException(key + " must be an Integer");
    }

    private static Boolean requiredBoolean(final Map<String, Object> item, final String key) {
        final Object value = required(item, key);
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        throw new IllegalArgumentException(key + " must be a Boolean");
    }

    private static Object required(final Map<String, Object> item, final String key) {
        if (!item.containsKey(key)) {
            throw new IllegalArgumentException("Missing required key: " + key);
        }
        return item.get(key);
    }

    private static Map<String, byte[]> castBytesMap(final Object value, final String key) {
        if (!(value instanceof Map<?, ?>)) {
            throw new IllegalArgumentException(key + " must be a Map<String, byte[]>");
        }
        final Map<String, byte[]> copy = new LinkedHashMap<String, byte[]>();
        for (final Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
            if (!(entry.getKey() instanceof String) || !(entry.getValue() instanceof byte[])) {
                throw new IllegalArgumentException(key + " must be a Map<String, byte[]>");
            }
            copy.put((String) entry.getKey(), ((byte[]) entry.getValue()).clone());
        }
        return copy;
    }

    private static List<Map<String, Object>> castMapList(final Object value, final String key) {
        if (!(value instanceof List<?>)) {
            throw new IllegalArgumentException(key + " must be a List<Map<String, Object>>");
        }
        final List<Map<String, Object>> items = new ArrayList<Map<String, Object>>();
        for (final Object item : (List<?>) value) {
            if (!(item instanceof Map<?, ?>)) {
                throw new IllegalArgumentException(key + " must be a List<Map<String, Object>>");
            }
            final Map<String, Object> cast = new LinkedHashMap<String, Object>();
            for (final Map.Entry<?, ?> entry : ((Map<?, ?>) item).entrySet()) {
                if (!(entry.getKey() instanceof String)) {
                    throw new IllegalArgumentException(key + " keys must be Strings");
                }
                cast.put((String) entry.getKey(), entry.getValue());
            }
            items.add(cast);
        }
        return items;
    }
}
