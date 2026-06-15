plugins {
    java
    id("com.gradleup.shadow") version "9.4.2"
}

group = "settingdust.janet"
version = "0.1.0"

val pluginEntryClass = "settingdust.janet.classtransform.ClassTransformPlugin"
val transformersOutputDir = layout.buildDirectory.dir("libs/transformers")

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(8))
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}

dependencies {
    compileOnly("com.gitee.ja-netfilter:ja-netfilter:2025.3.0")

    implementation("net.lenni0451.classtransform:core:1.15.0")
    implementation("net.lenni0451.classtransform:additionalclassprovider:1.15.0")
    implementation("net.lenni0451.classtransform:mixinstranslator:1.15.0")
    compileOnly("net.lenni0451.classtransform:mixinsdummy:1.15.0")

    testImplementation(platform("org.junit:junit-bom:5.10.2"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("com.gitee.ja-netfilter:ja-netfilter:2025.3.0")
}

val transformers by sourceSets.creating {
    java.srcDir("src/transformers/java")
    compileClasspath += sourceSets.main.get().output + configurations.compileClasspath.get() + configurations.runtimeClasspath.get()
}

tasks.named<JavaCompile>("compileTransformersJava") {
    destinationDirectory.set(transformersOutputDir)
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

tasks.named<com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar>("shadowJar") {
    archiveClassifier.set("all")

    dependencies {
        exclude(dependency("org.ow2.asm:.*:.*"))
        exclude(dependency("net.lenni0451.classtransform:mixinsdummy:.*"))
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

    manifest {
        attributes(
            "JANF-Plugin-Entry" to pluginEntryClass,
            "Implementation-Title" to rootProject.name,
            "Implementation-Version" to project.version,
        )
    }
}

tasks.named<Test>("test") {
    useJUnitPlatform()
}

tasks.named("build") {
    dependsOn(tasks.named("shadowJar"))
    dependsOn(tasks.named("compileTransformersJava"))
}
