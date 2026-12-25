plugins {
    alias(libs.plugins.android.application) apply false
    // Not applied: Android Gradle Plugin 9 has Kotlin built in. This line sets the Kotlin version it uses.
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
}
