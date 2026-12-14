/*
 * Wisperno Phone - Kotlin compile + JVM tests.
 * The APK itself is put together by build-apk.sh (aapt2 -> this compile -> dx -> zipalign -> apksigner),
 * without the Android Gradle Plugin. See BUILDING.md.
 */
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm") version "2.0.21"
}

val androidJar: String = (findProperty("androidJar") as String?) ?: System.getenv("ANDROID_JAR")
    ?: "${System.getProperty("user.home")}/android-sdk/platforms/android-35/android.jar"

repositories {
    mavenLocal() // big Robolectric jars cached here (Maven Central limits repeat downloads)
    mavenCentral()
    maven("https://repo1.maven.org/maven2")
}

sourceSets {
    main { java.srcDir("build/generated/r") }
    // Tests only touch the pure-JVM protocol code, never android.* classes.
    // "shots" renders the real screens with Robolectric to PNGs (gradle shots). Not part of the APK.
    create("shots") {
        compileClasspath += main.get().output
        runtimeClasspath += main.get().output
    }
}
configurations["shotsImplementation"].extendsFrom(configurations["implementation"])

dependencies {
    compileOnly(files(androidJar))
    implementation("com.google.zxing:core:3.5.3")
    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    "shotsImplementation"("org.robolectric:robolectric:4.14.1") {
        // androidx.test lives only on Google's Maven, which this build can't reach; src/shots has small stand-ins.
        exclude(group = "androidx.test")
        exclude(group = "androidx.test.espresso")
    }
    "shotsImplementation"("junit:junit:4.13.2")
    "shotsCompileOnly"(files(androidJar))
    // JUnit sees the test class before Robolectric's sandbox does, so plain android.* classes must be visible too.
    (findProperty("androidAllJar") as String?)?.let { "shotsRuntimeOnly"(files(it)) }
}

java {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
}


kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_1_8)
        // Old dexer (dx) can't desugar: keep everything free of invokedynamic.
        freeCompilerArgs.addAll(
            "-Xlambdas=class", "-Xsam-conversions=class", "-Xstring-concat=inline",
            "-Xno-param-assertions", "-Xno-call-assertions", "-Xno-receiver-assertions",
        )
    }
}

tasks.register<Copy>("runtimeJars") {
    from(configurations.runtimeClasspath)
    into(layout.buildDirectory.dir("runtime-jars"))
}

tasks.test {
    useJUnitPlatform()
    systemProperty("phoneLinkDir", file("../phone_link").absolutePath)
    systemProperty("python", (findProperty("python") as String?) ?: "python3")
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

val shots by tasks.registering(Test::class) {
    description = "Renders the app's main screens to PNGs with Robolectric (no emulator needed)."
    testClassesDirs = sourceSets["shots"].output.classesDirs
    val cfgDir = layout.buildDirectory.dir("shots-config").get().asFile
    classpath = sourceSets["shots"].runtimeClasspath + files(cfgDir)
    doFirst {
        // Robolectric reads the app's manifest and the resources that build-apk.sh linked (build/res/base.apk).
        val f = File(cfgDir, "com/android/tools/test_config.properties")
        f.parentFile.mkdirs()
        f.writeText("android_merged_manifest=${file("src/main/AndroidManifest.xml").absolutePath}\n" +
            "android_resource_apk=${layout.buildDirectory.file("res/base.apk").get().asFile.absolutePath}\n" +
            "android_custom_package=com.wisperno.phone\n")
    }
    useJUnit()
    systemProperty("shotsOut", (findProperty("shotsOut") as String?) ?: layout.buildDirectory.dir("shots").get().asFile.absolutePath)
    systemProperty("robolectric.graphicsMode", "NATIVE")
    jvmArgs("-Xmx3g")
    outputs.upToDateWhen { false }
    testLogging { events("passed", "failed"); showStandardStreams = true; exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
