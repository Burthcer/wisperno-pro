/*
 * Wisperno Phone. Build with the Android SDK: gradlew assembleRelease (see BUILDING.md).
 * The release build is signed when WISPERNO_KEYSTORE and WISPERNO_KEYSTORE_PASS are set.
 */
plugins {
    id("com.android.application") version "8.13.0"
    id("org.jetbrains.kotlin.android") version "2.2.10"
}

val keystorePath: String? = System.getenv("WISPERNO_KEYSTORE")
val keystorePass: String? = System.getenv("WISPERNO_KEYSTORE_PASS")

android {
    namespace = "com.wisperno.phone"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.wisperno.phone"
        minSdk = 26
        targetSdk = 35
        versionCode = 11
        versionName = "0.6.5"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    signingConfigs {
        if (keystorePath != null && keystorePass != null) create("release") {
            storeFile = file(keystorePath)
            storePassword = keystorePass
            keyAlias = System.getenv("WISPERNO_KEY_ALIAS") ?: "wisperno"
            keyPassword = keystorePass
        }
    }
    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = false
        }
    }
    buildFeatures { buildConfig = true }
    sourceSets["main"].assets.srcDir("../../assets/fonts")  // Inter Tight + JetBrains Mono, shared with the PC app
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.all {
            it.useJUnitPlatform()
            it.systemProperty("phoneLinkDir", file("../phone_link").absolutePath)
            it.systemProperty("python", (findProperty("python") as String?) ?: "python")
            it.testLogging { events("passed", "failed", "skipped") }
        }
    }
    lint {
        abortOnError = true
        // English-only app with text set in code, and versions pinned to what builds against API 35.
        disable += setOf("SetTextI18n", "OldTargetApi", "GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")
    implementation("androidx.camera:camera-view:1.4.2")
    implementation("com.google.zxing:core:3.5.3")

    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.10.2")

    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
