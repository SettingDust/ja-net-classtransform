package settingdust.janet.classtransform.compile;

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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.URL;
import java.security.CodeSource;
import java.util.*;

public final class EcjClassLoaderCompiler {
    static final String ECJ_MESSAGES_BASE_NAME = "org.eclipse.jdt.internal.compiler.problem.messages";
    static final String ECJ_MESSAGES_RESOURCE_PATH = "org/eclipse/jdt/internal/compiler/problem/messages.properties";

    private final List<ClassLoader> classLoaders;

    public EcjClassLoaderCompiler(final List<ClassLoader> classLoaders) {
        if (classLoaders == null) {
            this.classLoaders = Collections.emptyList();
        } else {
            this.classLoaders = Collections.unmodifiableList(new ArrayList<>(classLoaders));
        }
    }

    public EcjCompilationResult compile(final List<JavaSourceUnit> sources) {
        return compile(sources, Collections.<CompiledClass>emptyList());
    }

    public EcjCompilationResult compile(
            final List<JavaSourceUnit> sources,
            final List<CompiledClass> generatedClasses) {
        if (sources == null || sources.isEmpty()) {
            throw new IllegalArgumentException("sources must not be empty");
        }

        final List<EcjDiagnostic> diagnostics = new ArrayList<>();
        final Map<String, byte[]> classBytes = new LinkedHashMap<>();
        final ClassLoaderNameEnvironment nameEnvironment = new ClassLoaderNameEnvironment(
                sources,
                generatedClasses == null ? Collections.<CompiledClass>emptyList() : generatedClasses,
                classLoaders
        );

        final Thread thread = Thread.currentThread();
        final ClassLoader previousContextClassLoader = thread.getContextClassLoader();
        thread.setContextClassLoader(EcjClassLoaderCompiler.class.getClassLoader());
        try {
            final Compiler compiler = new Compiler(
                    nameEnvironment,
                    DefaultErrorHandlingPolicies.proceedWithAllProblems(),
                    new CompilerOptions(compilerSettings()),
                    new CollectingRequestor(classBytes, diagnostics),
                    new DefaultProblemFactory(Locale.ROOT)
            );
            compiler.compile(toCompilationUnits(sources));
        } finally {
            thread.setContextClassLoader(previousContextClassLoader);
            nameEnvironment.cleanup();
        }
        return new EcjCompilationResult(classBytes, diagnostics);
    }

    static String ecjProblemMessagesResourceDiagnostics() {
        final Thread thread = Thread.currentThread();
        final ClassLoader contextLoader = thread.getContextClassLoader();
        final ClassLoader problemFactoryLoader = DefaultProblemFactory.class.getClassLoader();
        final ClassLoader compilerLoader = EcjClassLoaderCompiler.class.getClassLoader();
        return "ClassTransform ECJ ResourceBundle diagnostics: "
                + "baseName=" + ECJ_MESSAGES_BASE_NAME
                + ", resourcePath=" + ECJ_MESSAGES_RESOURCE_PATH
                + ", tccl=" + loaderIdentity(contextLoader)
                + ", tcclResource=" + resourceUrl(contextLoader, ECJ_MESSAGES_RESOURCE_PATH)
                + ", defaultProblemFactoryLoader=" + loaderIdentity(problemFactoryLoader)
                + ", defaultProblemFactoryLoaderIdentity=" + identity(problemFactoryLoader)
                + ", defaultProblemFactoryModule=" + moduleDescription(DefaultProblemFactory.class)
                + ", defaultProblemFactoryCodeSource=" + codeSource(DefaultProblemFactory.class)
                + ", defaultProblemFactoryClassResource=" + DefaultProblemFactory.class.getResource("DefaultProblemFactory.class")
                + ", defaultProblemFactoryLoaderResource=" + resourceUrl(problemFactoryLoader, ECJ_MESSAGES_RESOURCE_PATH)
                + ", defaultProblemFactoryPackageMessagesStreamAvailable=" + resourceAsStreamAvailable(DefaultProblemFactory.class, "messages.properties")
                + ", defaultProblemFactoryModuleMessagesStreamAvailable=" + moduleResourceAsStreamAvailable(DefaultProblemFactory.class, ECJ_MESSAGES_RESOURCE_PATH)
                + ", ecjCompilerLoader=" + loaderIdentity(compilerLoader)
                + ", ecjCompilerCodeSource=" + codeSource(EcjClassLoaderCompiler.class)
                + ", ecjCompilerLoaderResource=" + resourceUrl(compilerLoader, ECJ_MESSAGES_RESOURCE_PATH);
    }

    private static String loaderIdentity(final ClassLoader loader) {
        return loader == null ? "bootstrap" : loader.getClass().getName() + "@" + identity(loader);
    }

    private static String identity(final Object object) {
        return object == null ? "0" : Integer.toHexString(System.identityHashCode(object));
    }

    private static URL resourceUrl(final ClassLoader loader, final String resourcePath) {
        return loader == null ? ClassLoader.getSystemResource(resourcePath) : loader.getResource(resourcePath);
    }

    private static CodeSource codeSource(final Class<?> type) {
        return type.getProtectionDomain() == null ? null : type.getProtectionDomain().getCodeSource();
    }

    private static boolean resourceAsStreamAvailable(final Class<?> type, final String resourceName) {
        final InputStream stream = type.getResourceAsStream(resourceName);
        if (stream == null) {
            return false;
        }
        try {
            return true;
        } finally {
            closeQuietly(stream);
        }
    }

    private static String moduleDescription(final Class<?> type) {
        try {
            final Object module = classModule(type);
            final Method isNamed = module.getClass().getMethod("isNamed");
            final Method getName = module.getClass().getMethod("getName");
            return String.valueOf(module)
                    + "[isNamed=" + isNamed.invoke(module)
                    + ", name=" + getName.invoke(module)
                    + "]";
        } catch (final ReflectiveOperationException e) {
            return "unavailable:" + e.getClass().getSimpleName();
        } catch (final RuntimeException e) {
            return "unavailable:" + e.getClass().getSimpleName();
        }
    }

    private static boolean moduleResourceAsStreamAvailable(final Class<?> type, final String resourcePath) {
        try {
            final Object module = classModule(type);
            final Method getResourceAsStream = module.getClass().getMethod("getResourceAsStream", String.class);
            final InputStream stream = (InputStream) getResourceAsStream.invoke(module, resourcePath);
            if (stream == null) {
                return false;
            }
            try {
                return true;
            } finally {
                closeQuietly(stream);
            }
        } catch (final ReflectiveOperationException e) {
            return false;
        } catch (final RuntimeException e) {
            return false;
        }
    }

    private static Object classModule(final Class<?> type) throws ReflectiveOperationException {
        final Method getModule = Class.class.getMethod("getModule");
        return getModule.invoke(type);
    }

    private static void closeQuietly(final InputStream stream) {
        try {
            stream.close();
        } catch (final IOException ignored) {
        }
    }

    private static boolean hasErrors(final List<EcjDiagnostic> diagnostics) {
        for (final EcjDiagnostic diagnostic : diagnostics) {
            if (diagnostic.isError()) {
                return true;
            }
        }
        return false;
    }

    private static ICompilationUnit[] toCompilationUnits(final List<JavaSourceUnit> sources) {
        final ICompilationUnit[] units = new ICompilationUnit[sources.size()];
        for (int i = 0; i < sources.size(); i++) {
            units[i] = new SourceCompilationUnit(sources.get(i));
        }
        return units;
    }

    private static Map<String, String> compilerSettings() {
        final Map<String, String> settings = new HashMap<>();
        settings.put(CompilerOptions.OPTION_Source, CompilerOptions.VERSION_1_8);
        settings.put(CompilerOptions.OPTION_TargetPlatform, CompilerOptions.VERSION_1_8);
        settings.put(CompilerOptions.OPTION_Compliance, CompilerOptions.VERSION_1_8);
        settings.put(CompilerOptions.OPTION_Encoding, "UTF-8");
        settings.put(CompilerOptions.OPTION_ReportDeprecation, CompilerOptions.IGNORE);
        settings.put(CompilerOptions.OPTION_Process_Annotations, CompilerOptions.DISABLED);
        settings.put(CompilerOptions.OPTION_PreserveUnusedLocal, CompilerOptions.PRESERVE);
        return settings;
    }

    private static final class CollectingRequestor implements ICompilerRequestor {
        private final Map<String, byte[]> classBytes;
        private final List<EcjDiagnostic> diagnostics;

        private CollectingRequestor(final Map<String, byte[]> classBytes, final List<EcjDiagnostic> diagnostics) {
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
                    diagnostics.add(new EcjDiagnostic(
                            new String(problem.getOriginatingFileName()),
                            problem.getSourceLineNumber(),
                            problem.getMessage(),
                            problem.isError()
                    ));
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
                final String className = CharOperation.toString(file.getCompoundName());
                classBytes.put(className, file.getBytes());
            }
        }
    }

    private static final class SourceCompilationUnit implements ICompilationUnit {
        private final JavaSourceUnit source;

        private SourceCompilationUnit(final JavaSourceUnit source) {
            this.source = source;
        }

        @Override
        public char[] getFileName() {
            return source.getFileName().toCharArray();
        }

        @Override
        public char[] getContents() {
            return source.getSource().toCharArray();
        }

        @Override
        public char[] getMainTypeName() {
            return source.getMainTypeName().toCharArray();
        }

        @Override
        public char[][] getPackageName() {
            if (source.getPackageName().isEmpty()) {
                return CharOperation.NO_CHAR_CHAR;
            }
            return CharOperation.splitOn('.', source.getPackageName().toCharArray());
        }

        @Override
        public boolean ignoreOptionalProblems() {
            return false;
        }
    }

    private static final class ClassLoaderNameEnvironment implements INameEnvironment {
        private final Map<String, SourceCompilationUnit> sourceUnits = new HashMap<>();
        private final Map<String, byte[]> generatedClassBytes = new HashMap<>();
        private final List<ClassLoader> classLoaders;

        private ClassLoaderNameEnvironment(
                final List<JavaSourceUnit> sources,
                final List<CompiledClass> generatedClasses,
                final List<ClassLoader> classLoaders
        ) {
            for (final JavaSourceUnit source : sources) {
                sourceUnits.put(source.getQualifiedName(), new SourceCompilationUnit(source));
            }
            for (final CompiledClass generatedClass : generatedClasses) {
                generatedClassBytes.put(generatedClass.getClassName(), generatedClass.getBytes());
            }
            this.classLoaders = classLoaders;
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

            final byte[] generatedBytes = generatedClassBytes.get(className);
            if (generatedBytes != null) {
                return toBinaryAnswer(className, generatedBytes);
            }

            final byte[] classLoaderBytes = readFromClassLoaders(className);
            if (classLoaderBytes != null) {
                return toBinaryAnswer(className, classLoaderBytes);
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
            return readResource(null, resourceName);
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

        private static byte[] readFully(final InputStream stream) throws IOException {
            final ByteArrayOutputStream output = new ByteArrayOutputStream();
            final byte[] buffer = new byte[8192];
            int read;
            while ((read = stream.read(buffer)) >= 0) {
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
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
