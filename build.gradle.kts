import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

plugins {
    java
    id("com.gradleup.shadow") version "9.4.2"
}

group = "settingdust.janet"
version = "0.1.0"

val pluginEntryClass = "settingdust.janet.classtransform.ClassTransformPlugin"
val transformersOutputDir = layout.buildDirectory.dir("libs/transformers")
val ecjVersion = "3.46.0"
val ecjRuntimeJarPath = "META-INF/janet/ecj/ecj-runtime.jar"
val isolatedPackagePrefix = "settingdust/janet/classtransform/compile/isolated"
val ecjDefaultProblemFactoryClass = "org/eclipse/jdt/internal/compiler/problem/DefaultProblemFactory.class"
val ecjProblemMessagesResource = "org/eclipse/jdt/internal/compiler/problem/messages.properties"

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(8))
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}

tasks.named<JavaCompile>("compileJava") {
    javaCompiler.set(javaToolchains.compilerFor {
        languageVersion.set(JavaLanguageVersion.of(25))
    })
    options.release.set(8)
}

dependencies {
    compileOnly("com.gitee.ja-netfilter:ja-netfilter:2025.3.0")

    implementation("net.lenni0451.classtransform:core:1.15.0")
    implementation("net.lenni0451.classtransform:additionalclassprovider:1.15.0")
    implementation("net.lenni0451.classtransform:mixinstranslator:1.15.0")
    implementation("net.lenni0451.classtransform:mixinsdummy:1.15.0")
    shadow("net.lenni0451.classtransform:core:1.15.0")
    shadow("net.lenni0451.classtransform:additionalclassprovider:1.15.0")
    shadow("net.lenni0451.classtransform:mixinstranslator:1.15.0")
    shadow("net.lenni0451.classtransform:mixinsdummy:1.15.0")

    implementation(fileTree("libs") { include("*.jar") })

    testImplementation(platform("org.junit:junit-bom:5.10.2"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("org.eclipse.jdt:ecj:$ecjVersion")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("com.gitee.ja-netfilter:ja-netfilter:2025.3.0")
    testRuntimeOnly("net.lenni0451.classtransform:mixinsdummy:1.15.0")
}

val ecjRuntime by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

dependencies {
    ecjRuntime("org.eclipse.jdt:ecj:$ecjVersion")
}

val transformers by sourceSets.creating {
    java.srcDir("src/transformers/java")
    compileClasspath += sourceSets.main.get().output + configurations.compileClasspath.get() + configurations.runtimeClasspath.get()
}

val isolatedEcjRuntime by sourceSets.creating {
    java.srcDir("src/isolatedEcjRuntime/java")
    resources.srcDir("src/isolatedEcjRuntime/resources")
    compileClasspath += ecjRuntime
}

val copyTransformerJavaSources by tasks.registering(Copy::class) {
    from("src/transformers/java") {
        include("**/*.java")
    }
    into(transformersOutputDir)
    outputs.upToDateWhen { false }
    doFirst {
        delete(transformersOutputDir)
    }
}

tasks.named<JavaCompile>("compileTransformersJava") {
    javaCompiler.set(javaToolchains.compilerFor {
        languageVersion.set(JavaLanguageVersion.of(25))
    })
    options.release.set(21)
}

tasks.named<JavaCompile>("compileIsolatedEcjRuntimeJava") {
    javaCompiler.set(javaToolchains.compilerFor {
        languageVersion.set(JavaLanguageVersion.of(25))
    })
    options.release.set(8)
}

tasks.named<JavaCompile>("compileTestJava") {
    javaCompiler.set(javaToolchains.compilerFor {
        languageVersion.set(JavaLanguageVersion.of(25))
    })
    options.release.set(8)
}

tasks.named<ProcessResources>("processTestResources") {
    dependsOn(ecjRuntimeJar)
    from(ecjRuntimeJar) {
        into(ecjRuntimeJarPath.substringBeforeLast('/'))
    }
}

tasks.named<Jar>("jar") {
    manifest {
        attributes(
            "JANF-Plugin-Entry" to pluginEntryClass,
            "Implementation-Title" to rootProject.name,
            "Implementation-Version" to project.version,
        )
    }
}

val ecjRuntimeJar by tasks.registering(Jar::class) {
    archiveFileName.set("ecj-runtime.jar")
    destinationDirectory.set(layout.buildDirectory.dir("janet/ecj"))
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE

    from({ ecjRuntime.map { zipTree(it) } }) {
        exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
    }
    from(isolatedEcjRuntime.output)
    from(sourceSets.main.map { it.output }) {
        include("$isolatedPackagePrefix/**")
    }
}

tasks.named<com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar>("shadowJar") {
    configurations.set(setOf(project.configurations.shadow.get()))
    dependsOn(ecjRuntimeJar)

    archiveClassifier.set("all")

    dependencies {
        exclude(dependency("org.ow2.asm:.*:.*"))
        exclude(dependency("com.google.errorprone:error_prone_annotations:.*"))
        exclude(dependency("com.google.j2objc:j2objc-annotations:.*"))
        exclude(dependency("org.jetbrains:annotations:.*"))
        exclude(dependency("org.jspecify:jspecify:.*"))
    }

    exclude("com/google/common/annotations/**")
    exclude("com/google/errorprone/annotations/**")
    exclude("com/google/j2objc/annotations/**")
    exclude("org/jetbrains/annotations/**")
    exclude("org/jspecify/annotations/**")
    exclude("$isolatedPackagePrefix/**")

    from(ecjRuntimeJar) {
        into(ecjRuntimeJarPath.substringBeforeLast('/'))
    }

    manifest {
        attributes(
            "JANF-Plugin-Entry" to pluginEntryClass,
            "Implementation-Title" to rootProject.name,
            "Implementation-Version" to project.version,
        )
    }
}

val verifyShadowJarEcjIsolation by tasks.registering {
    val shadowArchive = tasks.named<com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar>("shadowJar")
        .flatMap { it.archiveFile }
    val mainClasses = sourceSets.main.map { it.output.classesDirs }

    dependsOn(tasks.named("shadowJar"))
    inputs.file(shadowArchive)
    inputs.files(mainClasses)

    doLast {
        ZipFile(shadowArchive.get().asFile).use { archive ->
            val rootEcjEntry = archive.entries().asSequence()
                .firstOrNull { it.name.startsWith("org/eclipse/jdt/") }
            if (rootEcjEntry != null) {
                throw GradleException("ECJ entry must not be at shadow jar root: ${rootEcjEntry.name}")
            }

            val rootIsolatedEntry = archive.entries().asSequence()
                .firstOrNull { it.name.startsWith("$isolatedPackagePrefix/") }
            if (rootIsolatedEntry != null) {
                throw GradleException("Isolated ECJ runtime entry must not be at shadow jar root: ${rootIsolatedEntry.name}")
            }

            val nestedEntry = archive.getEntry(ecjRuntimeJarPath)
                ?: throw GradleException("Missing isolated ECJ runtime jar: $ecjRuntimeJarPath")

            val nestedEntries = archive.getInputStream(nestedEntry).use { input ->
                ZipInputStream(input).use { nestedArchive ->
                    generateSequence { nestedArchive.nextEntry }
                        .map { it.name }
                        .toSet()
                }
            }

            for (requiredEntry in listOf(ecjDefaultProblemFactoryClass, ecjProblemMessagesResource)) {
                if (requiredEntry !in nestedEntries) {
                    throw GradleException(
                        "Missing ECJ runtime entry in $ecjRuntimeJarPath: $requiredEntry"
                    )
                }
            }

            val isolatedImplementationExists = mainClasses.get().asFileTree.matching {
                include("$isolatedPackagePrefix/**")
            }.files.isNotEmpty()
            if (isolatedImplementationExists && nestedEntries.none { it.startsWith("$isolatedPackagePrefix/") }) {
                throw GradleException(
                    "Missing isolated implementation package in $ecjRuntimeJarPath: $isolatedPackagePrefix/**"
                )
            }
        }

        val forbiddenNeedles = listOf("org/eclipse/jdt", "org.eclipse.jdt")
        mainClasses.get().asFileTree.matching {
            include("**/*.class")
            exclude("$isolatedPackagePrefix/**")
        }.files.forEach { classFile ->
            val text = classFile.readBytes().toString(Charsets.ISO_8859_1)
            val needle = forbiddenNeedles.firstOrNull { text.contains(it) }
            if (needle != null) {
                throw GradleException(
                    "Main runtime class must not reference ECJ outside $ecjRuntimeJarPath: "
                        + "${classFile.relativeTo(project.layout.buildDirectory.get().asFile)} contains $needle"
                )
            }
        }
    }
}

tasks.named<Test>("test") {
    javaLauncher.set(javaToolchains.launcherFor {
        languageVersion.set(JavaLanguageVersion.of(25))
    })
    dependsOn(ecjRuntimeJar)
    useJUnitPlatform()
}

tasks.named("build") {
    dependsOn(tasks.named("shadowJar"))
    dependsOn(copyTransformerJavaSources)
    dependsOn(verifyShadowJarEcjIsolation)
}
