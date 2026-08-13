import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.shamsway.omni"
    // 37 is forced by compose-bom 2026.08.00 — androidx.compose.ui:ui-android:1.12.0
    // refuses to be consumed by anything compiling against 36. targetSdk stays at 36
    // on purpose: that one opts into new runtime behaviour and is a separate decision.
    compileSdk = 37

    defaultConfig {
        applicationId = "com.shamsway.omni"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        // Off by default since AGP 8. Needed for BuildConfig.DEBUG, which is
        // what gates the Health Connect test-ride button out of release builds.
        buildConfig = true
    }
}

// AGP 9 dropped android.kotlinOptions; jvmTarget now lives on the Kotlin
// extension and must match compileOptions above.
kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.08.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    // @Preview lives here, and the ride screen's previews are in main/, not debug/.
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    // LocalLifecycleOwner + collectAsStateWithLifecycle. The Compose-UI copy of
    // LocalLifecycleOwner is deprecated in favour of this one.
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.core:core-ktx:1.19.0")
    // Health Connect. 1.1.0 is the current stable; 1.2.0-alpha05 is newer but
    // this is a phone app that has to keep working, not a preview target.
    // minSdk 26 satisfies the library, but the *provider* only exists from
    // API 28 up (in-app on 28-33, in the platform from 34), so API 26-27 fall
    // into HealthConnectAvailability.UNSUPPORTED and the feature switches off.
    implementation("androidx.health.connect:connect-client:1.1.0")
    // Vico 3.x merged the old :core artifact into :compose; :compose-m3 adds only
    // rememberM3VicoTheme, which maps MaterialTheme.colorScheme onto chart chrome.
    implementation("com.patrykandpatrick.vico:compose:3.2.3")
    implementation("com.patrykandpatrick.vico:compose-m3:3.2.3")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
