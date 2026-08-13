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
    implementation("androidx.core:core-ktx:1.19.0")
    // Vico 3.x merged the old :core artifact into :compose; :compose-m3 adds only
    // rememberM3VicoTheme, which maps MaterialTheme.colorScheme onto chart chrome.
    implementation("com.patrykandpatrick.vico:compose:3.2.3")
    implementation("com.patrykandpatrick.vico:compose-m3:3.2.3")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
