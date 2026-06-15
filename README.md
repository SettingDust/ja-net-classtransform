# ja-netfilter ClassTransform Plugin

This project is a minimal ja-netfilter plugin that bootstraps Lenni0451/ClassTransform during ja-netfilter plugin initialization.

## Build

Use the Gradle wrapper from the project root:

```bat
.\gradlew.bat clean shadowJar
```

The deployable artifact is generated at:

```text
build/libs/ja-netfilter-classtransform-plugin-0.1.0-all.jar
```

The project resolves ja-netfilter `2025.3.0` from JitPack and ClassTransform from Maven Central. It also includes ClassTransform's `additionalclassprovider` and `mixinstranslator` submodules at runtime for richer class provider options and Mixin-annotation-based transformer translation.

ClassTransform's own annotation API, `net/lenni0451/classtransform/annotations/**`, is intentionally kept in the shadow jar so runtime transformer discovery and externally compiled transformers can use the same ClassTransform annotation types. `net.lenni0451.classtransform:mixinsdummy` remains compile-only because Mixin annotation stubs are only needed to compile Mixin-style transformer declarations.

Annotation-only dependencies are excluded from the shadow jar when they only provide type/nullability metadata: `com.google.errorprone:error_prone_annotations`, `com.google.j2objc:j2objc-annotations`, `org.jetbrains:annotations`, and `org.jspecify:jspecify`. Google annotation packages that live inside bundled Guava classes, such as `com/google/common/annotations/**`, are also excluded. These annotations are kept out of the plugin jar because they are not required at runtime.

## Transformer Source Set

Author project-local transformer classes under:

```text
src/transformers/java
```

The dedicated `transformers` source set compiles against the plugin's main classes and dependency classpath, including ClassTransform APIs and compile-only annotations already used by the plugin. `./gradlew.bat build` compiles these sources to:

```text
build/libs/transformers
```

For example, `src/transformers/java/example/MyTransformer.java` is emitted as `build/libs/transformers/example/MyTransformer.class`. These transformer classes are not included in the plugin shadow jar. This directory is developer build output only; copy the compiled package tree under the deployed config-folder transformer directory when you want to use those classes at runtime.

## Plugin Entry

`build.gradle.kts` writes the ja-netfilter manifest attribute into both `jar` and `shadowJar` outputs:

```text
JANF-Plugin-Entry: settingdust.janet.classtransform.ClassTransformPlugin
```

ja-netfilter loads this entry class and calls `PluginEntry.init(Environment, PluginConfig)`. The entry gets `Instrumentation` from `Environment`, creates a ClassTransform `TransformerManager` backed by instrumentation plus the conventional config-folder transformer class directory when present, registers discovered concrete transformer class names, and hooks the JVM instrumentation.

`PluginEntry.getTransformers()` intentionally returns an empty list. This plugin lets ClassTransform own bytecode dispatch instead of mixing ClassTransform with ja-netfilter `MyTransformer` dispatch.

## Deployment

Copy the `*-all.jar` shadow jar to the ja-netfilter plugin directory used by the target application:

- `plugins/` for a shared ja-netfilter plugin directory.
- `plugins-<app>/` for an application-specific plugin directory.

Restart the target JVM after copying the jar so ja-netfilter can discover the manifest and initialize the plugin.

## Runtime Transformer Discovery

Normal use requires no transformer directory config. On plugin initialization, the runtime scans this conventional deployed compiled-class directory:

```text
<config-dir>/transformers
```

`<config-dir>` is the parent directory of the ja-netfilter plugin config file represented by `PluginConfig.getFile()`. The directory is not resolved from the JVM working directory and does not point at Gradle `build/libs` unless you explicitly copy files there. The expected authoring/deployment workflow is:

1. Write transformer Java sources under `src/transformers/java`.
2. Run `./gradlew.bat build` from the project root.
3. Copy the compiled transformer package tree from `build/libs/transformers` into `<config-dir>/transformers` in the target ja-netfilter deployment.
4. Deploy the plugin shadow jar and restart the target JVM.

The scanner recursively finds top-level `.class` files, converts each path under `<config-dir>/transformers` to a binary class name, and calls `TransformerManager.addTransformer(className)` for each discovered transformer. Inner-class files containing `$` are skipped because their owning top-level transformer is registered instead. Package wildcards such as `pkg.*` or `pkg.**` are not used. If `<config-dir>/transformers` is absent, startup continues with no discovered deployed transformers.

Backward compatibility: legacy `transformerJavaSources` and `transformerCompileOutputDir` config keys are still accepted but optional and deprecated. If `transformerJavaSources` is present, those `.java` files are compiled at runtime and the resulting output directory is scanned. If `transformerCompileOutputDir` is omitted in that legacy path, the output directory defaults to `<config-dir>/transformers`. Runtime source compilation still requires a JDK with `javax.tools.JavaCompiler`; prefer the build-time source-set workflow above for normal use.

### How to test transformer discovery

Unit tests create temporary config directories and assert that the default scan directory is derived from the temporary config file parent, then place fixture `.class` files under that temp `transformers` folder. This proves discovery is independent of the real project `build/libs` output and the process working directory. For manual validation, build the project, copy `build/libs/transformers/**` into the target ja-netfilter config directory's `transformers/` child, start the target JVM, and verify your transformer class callbacks run.

All discovered or configured transformer code is trusted executable code loaded into the target JVM without sandboxing, and its ClassTransform callbacks can affect application bytecode.

## Runtime Risks

- Transformer order matters: ja-netfilter and ClassTransform both install `ClassFileTransformer` instances, so validate actual ordering in the target application.
- Already-loaded classes may not be transformed unless the target class supports retransformation and your integration explicitly triggers it.
- Retransform behavior can differ by JVM, target class, and agent setup; test with the real application startup path.
- Dependency conflicts are possible in instrumented JVMs. This plugin keeps ClassTransform packages unrelocated for external transformer compatibility and excludes ASM from the shadow jar because the target ja-netfilter runtime is expected to provide ASM.
- Google, JetBrains, and JSpecify annotation-only packages are not shadowed. ClassTransform's own annotations are packaged and must remain available in the plugin jar.
