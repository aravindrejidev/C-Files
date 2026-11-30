// Top-level build file. Plugins are declared here (apply false) so every module shares one
// Gradle plugin class loader (same pattern as the AndroidLiquidGlass template).
plugins {
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.multiplatform.library) apply false
}
