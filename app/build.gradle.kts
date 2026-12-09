plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Release builds get their version from the git tag (see .github/workflows/release.yml): -PappVersion=1.2.3
val appVersion = (findProperty("appVersion") as String?)?.removePrefix("v") ?: "0.1.0"
val appVersionCode = appVersion.split(".").map { it.toInt() }.let { (major, minor, patch) -> major * 10000 + minor * 100 + patch }

android {
    namespace = "io.nonfinite.faceplate"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "io.nonfinite.faceplate"
        // Fire OS 8 (Fire HD 10 of 2021 and 2023, once updated) is Android 11 = API 30; Fire OS 7 (the 2021 model as
        // shipped, the 2019 model) is Android 9 = API 28. Everything the app does exists from 28.
        minSdk = 28
        targetSdk {
            version = release(37)
        }
        versionCode = appVersionCode
        versionName = appVersion
    }

    // Every release must be signed with the same key, or Android refuses to install it as an update.
    val keystore = System.getenv("HOMEKIOSK_KEYSTORE")
    signingConfigs {
        if (keystore != null) {
            create("release") {
                storeFile = file(keystore)
                storePassword = System.getenv("HOMEKIOSK_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("HOMEKIOSK_KEY_ALIAS")
                keyPassword = System.getenv("HOMEKIOSK_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true // VERSION_NAME in deviceInfo
    }
    lint {
        warningsAsErrors = true
        abortOnError = true
        checkDependencies = true
        // BatteryLife: a Play policy check; the app is sideloaded and an always-on wall tablet is the accepted use.
        disable += "BatteryLife"
        // Outdated-dependency checks depend on what was published today; `-PstrictVersions` makes them errors.
        val versionChecks = setOf("NewerVersionAvailable", "GradleDependency", "AndroidGradlePluginVersion")
        if (providers.gradleProperty("strictVersions").isPresent) {
            enable += versionChecks
            error += versionChecks
        } else {
            informational += versionChecks
        }
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
    }
}

// Robolectric (SettingsStoreTest) downloads its Android image from Maven Central at test time; behind a proxy that
// rate-limits Central, `-ProbolectricRepo=<mirror url>` points it elsewhere.
tasks.withType<Test>().configureEach {
    providers.gradleProperty("robolectricRepo").orNull?.let { systemProperty("robolectric.dependency.repo.url", it) }
}

kotlin {
    compilerOptions {
        allWarningsAsErrors = true
        progressiveMode = true
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.activity.compose)
    implementation(libs.core.ktx)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.service)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.serialization.json)
    implementation(libs.coroutines.android)
    implementation(libs.datastore.preferences)
    implementation(libs.webkit)
    implementation(libs.okhttp)
    implementation(libs.paho.mqtt)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.robolectric)
}
