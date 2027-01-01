import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "dev.noteschat"
    compileSdk { version = release(37) { minorApiLevel = 1 } }

    defaultConfig {
        applicationId = "dev.noteschat"
        minSdk = 34
        targetSdk = 36
        versionCode = 32
        versionName = "0.30"
        ndk { abiFilters += "arm64-v8a" }
    }

    // One fixed key, so that every build installs over the last one and the notes are kept. The key and
    // keystore.properties are not in the repository. Without them, the debug key of this computer is used.
    val key = rootProject.file("keystore.properties").takeIf { it.isFile }
        ?.let { file -> Properties().apply { file.inputStream().use(::load) } }
    if (key != null) signingConfigs.create("personal") {
        storeFile = rootProject.file(key.getProperty("file"))
        storePassword = key.getProperty("password")
        keyAlias = key.getProperty("alias")
        keyPassword = key.getProperty("password")
    }
    val signing = signingConfigs.getByName(if (key != null) "personal" else "debug")

    buildTypes {
        debug { signingConfig = signing }
        release {
            // Not minified: the runtime finds its classes by name from native code.
            isMinifyEnabled = false
            signingConfig = signing
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    packaging {
        // Compressed inside the APK, for a much smaller download. Android unpacks them when installing.
        dex { useLegacyPackaging = true }
        jniLibs { useLegacyPackaging = true }
    }
    testOptions { unitTests.isIncludeAndroidResources = true }
}

// Names the APK after its version, for example NotesChat-0.12-release.apk.
base { archivesName = "NotesChat-${android.defaultConfig.versionName}" }

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        // LiteRT-LM is built with a newer Kotlin than this project.
        freeCompilerArgs.add("-Xskip-metadata-version-check")
    }
}

dependencies {
    implementation(libs.litertlm)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.core.ktx)
    implementation(libs.coroutines.android)
    implementation(libs.play.auth)
    testImplementation(libs.junit)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test)
    testImplementation(libs.robolectric)
    debugImplementation(libs.compose.ui.test.manifest)
}
