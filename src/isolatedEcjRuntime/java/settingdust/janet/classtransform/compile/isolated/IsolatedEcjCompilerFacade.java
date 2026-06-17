package settingdust.janet.classtransform.compile.isolated;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.eclipse.jdt.core.compiler.CategorizedProblem;
import org.eclipse.jdt.core.compiler.CharOperation;
import org.eclipse.jdt.internal.compiler.ClassFile;
import org.eclipse.jdt.internal.compiler.CompilationResult;
import org.eclipse.jdt.internal.compiler.Compiler;
import org.eclipse.jdt.internal.compiler.DefaultErrorHandlingPolicies;
import org.eclipse.jdt.internal.compiler.ICompilerRequestor;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileReader;
import org.eclipse.jdt.internal.compiler.env.ICompilationUnit;
import org.eclipse.jdt.internal.compiler.env.INameEnvironment;
import org.eclipse.jdt.internal.compiler.env.NameEnvironmentAnswer;
import org.eclipse.jdt.internal.compiler.impl.CompilerOptions;
import org.eclipse.jdt.internal.compiler.problem.DefaultProblemFactory;

public final class IsolatedEcjCompilerFacade {
    private static final String SOURCE_FILE_NAME = "fileName";
    private static final String SOURCE_SOURCE = "source";
    private static final String SOURCE_PACKAGE_NAME = "packageName";
    private static final String SOURCE_MAIN_TYPE_NAME = "mainTypeName";
    private static final String RESULT_SUCCESS = "success";
    private static final String RESULT_CLASSES = "classes";
    private static final String RESULT_DIAGNOSTICS = "diagnostics";
    private static final String DIAGNOSTIC_SOURCE_PATH = "sourcePath";
    private static final String DIAGNOSTIC_LINE = "line";
    private static final String DIAGNOSTIC_MESSAGE = "message";
    private static final String DIAGNOSTIC_ERROR = "error";

    public IsolatedEcjCompilerFacade() {
    }

    public Map<String, Object> compile(
        final List<Map<String, Object>> sources,
        final Map<String, byte[]> generatedBytes,
        final List<ClassLoader> visibilityLoaders,
        final List<String> pluginClasspathJars
    ) {
        final List<SourceItem> sourceItems = validateSources(sources);
        final Map<String, byte[]> generatedClassBytes = validateGeneratedBytes(generatedBytes);
        final List<ClassLoader> dependencyLoaders = validateVisibilityLoaders(visibilityLoaders);
        final List<String> pluginJars = validatePluginClasspathJars(pluginClasspathJars);
        final List<Map<String, Object>> diagnostics = new ArrayList<Map<String, Object>>();
        final Map<String, byte[]> classBytes = new LinkedHashMap<String, byte[]>();
        final ClassLoaderNameEnvironment nameEnvironment = new ClassLoaderNameEnvironment(
            sourceItems,
            generatedClassBytes,
            dependencyLoaders,
            pluginJars
        );

        final Thread thread = Thread.currentThread();
        final ClassLoader previousContextClassLoader = thread.getContextClassLoader();
        thread.setContextClassLoader(IsolatedEcjCompilerFacade.class.getClassLoader());
        try {
            final Compiler compiler = new Compiler(
                nameEnvironment,
                DefaultErrorHandlingPolicies.proceedWithAllProblems(),
                new CompilerOptions(compilerSettings()),
                new CollectingRequestor(classBytes, diagnostics),
                new DefaultProblemFactory(Locale.ROOT)
            );
            compiler.compile(toCompilationUnits(sourceItems));
        } finally {
            thread.setContextClassLoader(previousContextClassLoader);
            nameEnvironment.cleanup();
        }

        final Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put(RESULT_SUCCESS, Boolean.valueOf(!hasErrors(diagnostics)));
        result.put(RESULT_CLASSES, copyBytesMap(classBytes));
        result.put(RESULT_DIAGNOSTICS, Collections.unmodifiableList(diagnostics));
        return Collections.unmodifiableMap(result);
    }

    private static List<SourceItem> validateSources(final List<Map<String, Object>> sources) {
        if (sources == null || sources.isEmpty()) {
            throw new IllegalArgumentException("sources must not be empty");
        }
        final List<SourceItem> sourceItems = new ArrayList<SourceItem>();
        for (final Object source : sources) {
            if (!(source instanceof Map<?, ?>)) {
                throw new IllegalArgumentException("sources must be a List<Map<String, Object>>");
            }
            final Map<?, ?> item = (Map<?, ?>) source;
            final String fileName = requiredString(item, SOURCE_FILE_NAME);
            final String sourceText = requiredString(item, SOURCE_SOURCE);
            final String packageName = requiredString(item, SOURCE_PACKAGE_NAME);
            final String mainTypeName = requiredString(item, SOURCE_MAIN_TYPE_NAME);
            if (fileName.trim().isEmpty()) {
                throw new IllegalArgumentException(SOURCE_FILE_NAME + " must not be blank");
            }
            if (mainTypeName.trim().isEmpty()) {
                throw new IllegalArgumentException(SOURCE_MAIN_TYPE_NAME + " must not be blank");
            }
            sourceItems.add(new SourceItem(fileName, sourceText, packageName, mainTypeName));
        }
        return Collections.unmodifiableList(sourceItems);
    }

    private static Map<String, byte[]> validateGeneratedBytes(final Map<String, byte[]> generatedBytes) {
        if (generatedBytes == null) {
            throw new IllegalArgumentException("generatedBytes must not be null");
        }
        final Map<String, byte[]> copy = new LinkedHashMap<String, byte[]>();
        for (final Map.Entry<?, ?> entry : generatedBytes.entrySet()) {
            if (!(entry.getKey() instanceof String) || !(entry.getValue() instanceof byte[])) {
                throw new IllegalArgumentException("generatedBytes must be a Map<String, byte[]>");
            }
            final String className = (String) entry.getKey();
            if (className.trim().isEmpty()) {
                throw new IllegalArgumentException("generatedBytes class names must not be blank");
            }
            copy.put(className, ((byte[]) entry.getValue()).clone());
        }
        return copy;
    }

    private static List<ClassLoader> validateVisibilityLoaders(final List<ClassLoader> visibilityLoaders) {
        if (visibilityLoaders == null) {
            throw new IllegalArgumentException("visibilityLoaders must not be null");
        }
        final List<ClassLoader> copy = new ArrayList<ClassLoader>();
        for (final Object loader : visibilityLoaders) {
            if (!(loader instanceof ClassLoader)) {
                throw new IllegalArgumentException("visibilityLoaders must contain only ClassLoader instances");
            }
            copy.add((ClassLoader) loader);
        }
        return Collections.unmodifiableList(copy);
    }

    private static List<String> validatePluginClasspathJars(final List<String> pluginClasspathJars) {
        if (pluginClasspathJars == null || pluginClasspathJars.isEmpty()) {
            return Collections.emptyList();
        }
        final List<String> jars = new ArrayList<String>();
        for (final String jar : pluginClasspathJars) {
            if (jar == null || jar.trim().isEmpty()) {
                throw new IllegalArgumentException("plugin classpath jar path must not be blank");
            }
            jars.add(jar);
        }
        return Collections.unmodifiableList(jars);
    }

    private static String requiredString(final Map<?, ?> item, final String key) {
        if (!item.containsKey(key)) {
            throw new IllegalArgumentException("Missing required key: " + key);
        }
        final Object value = item.get(key);
        if (value instanceof String) {
            return (String) value;
        }
        throw new IllegalArgumentException(key + " must be a String");
    }

    private static Map<String, String> compilerSettings() {
        final Map<String, String> settings = new HashMap<String, String>();
        settings.put(CompilerOptions.OPTION_Source, CompilerOptions.VERSION_1_8);
        settings.put(CompilerOptions.OPTION_TargetPlatform, CompilerOptions.VERSION_1_8);
        settings.put(CompilerOptions.OPTION_Compliance, CompilerOptions.VERSION_1_8);
        settings.put(CompilerOptions.OPTION_Encoding, "UTF-8");
        settings.put(CompilerOptions.OPTION_ReportDeprecation, CompilerOptions.IGNORE);
        settings.put(CompilerOptions.OPTION_Process_Annotations, CompilerOptions.DISABLED);
        settings.put(CompilerOptions.OPTION_PreserveUnusedLocal, CompilerOptions.PRESERVE);
        return settings;
    }

    private static ICompilationUnit[] toCompilationUnits(final List<SourceItem> sourceItems) {
        final ICompilationUnit[] units = new ICompilationUnit[sourceItems.size()];
        for (int i = 0; i < sourceItems.size(); i++) {
            units[i] = new SourceCompilationUnit(sourceItems.get(i));
        }
        return units;
    }

    private static boolean hasErrors(final List<Map<String, Object>> diagnostics) {
        for (final Map<String, Object> diagnostic : diagnostics) {
            if (Boolean.TRUE.equals(diagnostic.get(DIAGNOSTIC_ERROR))) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, byte[]> copyBytesMap(final Map<String, byte[]> source) {
        final Map<String, byte[]> copy = new LinkedHashMap<String, byte[]>();
        for (final Map.Entry<String, byte[]> entry : source.entrySet()) {
            copy.put(entry.getKey(), entry.getValue().clone());
        }
        return Collections.unmodifiableMap(copy);
    }

    private static byte[] readFully(final InputStream stream) throws IOException {
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        final byte[] buffer = new byte[8192];
        int read;
        while ((read = stream.read(buffer)) >= 0) {
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }

    private static final class SourceItem {
        private final String fileName;
        private final String source;
        private final String packageName;
        private final String mainTypeName;

        private SourceItem(
            final String fileName,
            final String source,
            final String packageName,
            final String mainTypeName
        ) {
            this.fileName = fileName;
            this.source = source;
            this.packageName = packageName;
            this.mainTypeName = mainTypeName;
        }

        private String qualifiedName() {
            if (packageName.isEmpty()) {
                return mainTypeName;
            }
            return packageName + "." + mainTypeName;
        }
    }

    private static final class CollectingRequestor implements ICompilerRequestor {
        private final Map<String, byte[]> classBytes;
        private final List<Map<String, Object>> diagnostics;

        private CollectingRequestor(
            final Map<String, byte[]> classBytes,
            final List<Map<String, Object>> diagnostics
        ) {
            this.classBytes = classBytes;
            this.diagnostics = diagnostics;
        }

        @Override
        public void acceptResult(final CompilationResult result) {
            final CategorizedProblem[] problems = result.getAllProblems();
            if (problems != null) {
                for (final CategorizedProblem problem : problems) {
                    if (problem == null) {
                        continue;
                    }
                    final Map<String, Object> diagnostic = new LinkedHashMap<String, Object>();
                    diagnostic.put(DIAGNOSTIC_SOURCE_PATH, new String(problem.getOriginatingFileName()));
                    diagnostic.put(DIAGNOSTIC_LINE, Integer.valueOf(problem.getSourceLineNumber()));
                    diagnostic.put(DIAGNOSTIC_MESSAGE, problem.getMessage());
                    diagnostic.put(DIAGNOSTIC_ERROR, Boolean.valueOf(problem.isError()));
                    diagnostics.add(Collections.unmodifiableMap(diagnostic));
                }
            }

            if (result.hasErrors()) {
                return;
            }

            final ClassFile[] files = result.getClassFiles();
            if (files == null) {
                return;
            }
            for (final ClassFile file : files) {
                classBytes.put(CharOperation.toString(file.getCompoundName()), file.getBytes());
            }
        }
    }

    private static final class SourceCompilationUnit implements ICompilationUnit {
        private final SourceItem source;

        private SourceCompilationUnit(final SourceItem source) {
            this.source = source;
        }

        @Override
        public char[] getFileName() {
            return source.fileName.toCharArray();
        }

        @Override
        public char[] getContents() {
            return source.source.toCharArray();
        }

        @Override
        public char[] getMainTypeName() {
            return source.mainTypeName.toCharArray();
        }

        @Override
        public char[][] getPackageName() {
            if (source.packageName.isEmpty()) {
                return CharOperation.NO_CHAR_CHAR;
            }
            return CharOperation.splitOn('.', source.packageName.toCharArray());
        }

        @Override
        public boolean ignoreOptionalProblems() {
            return false;
        }
    }

    private static final class ClassLoaderNameEnvironment implements INameEnvironment {
        private final Map<String, SourceCompilationUnit> sourceUnits = new HashMap<String, SourceCompilationUnit>();
        private final Map<String, byte[]> generatedClassBytes;
        private final List<ClassLoader> classLoaders;
        private final List<String> pluginClasspathJars;

        private ClassLoaderNameEnvironment(
            final List<SourceItem> sources,
            final Map<String, byte[]> generatedClassBytes,
            final List<ClassLoader> classLoaders,
            final List<String> pluginClasspathJars
        ) {
            for (final SourceItem source : sources) {
                sourceUnits.put(source.qualifiedName(), new SourceCompilationUnit(source));
            }
            this.generatedClassBytes = new HashMap<String, byte[]>(generatedClassBytes);
            this.classLoaders = classLoaders;
            this.pluginClasspathJars = pluginClasspathJars;
        }

        @Override
        public NameEnvironmentAnswer findType(final char[][] compoundTypeName) {
            return findClass(CharOperation.toString(compoundTypeName));
        }

        @Override
        public NameEnvironmentAnswer findType(final char[] typeName, final char[][] packageName) {
            final String packagePart = CharOperation.toString(packageName);
            final String name = packagePart.isEmpty() ? new String(typeName) : packagePart + "." + new String(typeName);
            return findClass(name);
        }

        @Override
        public boolean isPackage(final char[][] parentPackageName, final char[] packageName) {
            final String parent = CharOperation.toString(parentPackageName);
            final String name = parent.isEmpty() ? new String(packageName) : parent + "." + new String(packageName);
            return findClass(name) == null;
        }

        @Override
        public void cleanup() {
            sourceUnits.clear();
            generatedClassBytes.clear();
        }

        private NameEnvironmentAnswer findClass(final String className) {
            final SourceCompilationUnit sourceUnit = sourceUnits.get(className);
            if (sourceUnit != null) {
                return new NameEnvironmentAnswer(sourceUnit, null);
            }
            final byte[] classLoaderBytes = readFromClassLoaders(className);
            if (classLoaderBytes != null) {
                return toBinaryAnswer(className, classLoaderBytes);
            }
            final byte[] pluginJarBytes = readFromPluginClasspathJars(className);
            if (pluginJarBytes != null) {
                return toBinaryAnswer(className, pluginJarBytes);
            }
            final byte[] generatedBytes = generatedClassBytes.get(className);
            if (generatedBytes != null) {
                return toBinaryAnswer(className, generatedBytes);
            }
            final byte[] systemBytes = readFromSystemResources(className);
            if (systemBytes != null) {
                return toBinaryAnswer(className, systemBytes);
            }
            return null;
        }

        private byte[] readFromClassLoaders(final String className) {
            final String resourceName = className.replace('.', '/') + ".class";
            for (final ClassLoader classLoader : classLoaders) {
                final byte[] bytes = readResource(classLoader, resourceName);
                if (bytes != null) {
                    return bytes;
                }
            }
            return null;
        }

        private byte[] readFromSystemResources(final String className) {
            final String resourceName = className.replace('.', '/') + ".class";
            if (resourceName.startsWith("org/spongepowered/asm/mixin/")) {
                return null;
            }
            return readResource(null, resourceName);
        }

        private byte[] readFromPluginClasspathJars(final String className) {
            final String resourceName = className.replace('.', '/') + ".class";
            for (final String pluginClasspathJar : pluginClasspathJars) {
                final byte[] bytes = readZipEntry(pluginClasspathJar, resourceName);
                if (bytes != null) {
                    return bytes;
                }
            }
            return null;
        }

        private static byte[] readZipEntry(final String jarPath, final String resourceName) {
            try (ZipFile zipFile = new ZipFile(jarPath)) {
                final ZipEntry entry = zipFile.getEntry(resourceName);
                if (entry == null) {
                    return null;
                }
                return readFully(zipFile.getInputStream(entry));
            } catch (final IOException e) {
                throw new IllegalStateException("Failed to read plugin classpath resource " + resourceName + " from " + jarPath, e);
            }
        }

        private static byte[] readResource(final ClassLoader classLoader, final String resourceName) {
            final InputStream stream = classLoader == null
                ? ClassLoader.getSystemResourceAsStream(resourceName)
                : classLoader.getResourceAsStream(resourceName);
            if (stream == null) {
                return null;
            }
            try {
                return readFully(stream);
            } catch (final IOException e) {
                throw new IllegalStateException("Failed to read class resource " + resourceName, e);
            } finally {
                try {
                    stream.close();
                } catch (final IOException ignored) {
                }
            }
        }

        private static NameEnvironmentAnswer toBinaryAnswer(final String className, final byte[] bytes) {
            try {
                return new NameEnvironmentAnswer(
                    new ClassFileReader(bytes, className.replace('.', '/').toCharArray(), true),
                    null
                );
            } catch (final RuntimeException e) {
                throw e;
            } catch (final Exception e) {
                throw new IllegalStateException("Failed to read binary class " + className, e);
            }
        }
    }
}
