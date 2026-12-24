plugins {
    id("com.android.application") version "9.5.3" apply false
    // Kotlin itself is built into AGP 9; these plugins set the Kotlin version (2.5.0).
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.5.0" apply false
    id("com.google.devtools.ksp") version "2.3.15" apply false
    id("androidx.room") version "2.8.5" apply false
}
