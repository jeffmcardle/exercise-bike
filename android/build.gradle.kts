plugins {
    // AGP 9 has built-in Kotlin support, so there is no org.jetbrains.kotlin.android
    // here — applying it now fails outright. The Compose compiler plugin is still
    // separate and its version must track AGP's bundled Kotlin.
    id("com.android.application") version "9.3.1" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.10" apply false
}
