buildscript {
    dependencies {
        // AGP 9 applies Kotlin itself (built-in Kotlin) using its bundled KGP; pin KGP to our Kotlin version.
        classpath(libs.kotlin.gradle.plugin)
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}
