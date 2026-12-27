plugins {
    id("com.android.application")
    id("com.chaquo.python")
}

android {
    namespace = "dev.noteschat.musictest"
    compileSdk = 37

    defaultConfig {
        // Its own id, so it can't touch Notes Chat or its notes.
        applicationId = "dev.noteschat.musictest"
        minSdk = 34
        targetSdk = 36
        versionCode = 1
        versionName = "1"
        ndk { abiFilters += "arm64-v8a" }
    }

    buildTypes {
        release { signingConfig = signingConfigs.getByName("debug") }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

chaquopy {
    defaultConfig {
        version = "3.12"
        pip { install("ytmusicapi==1.12.5") }
        extractPackages("ytmusicapi") // It opens its translation files by path.
    }
}
