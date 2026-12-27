import java.util.Properties

// Plugin versions are set in the root build.gradle.kts.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
    id("androidx.room")
}

// The version comes from git: the last tag, such as v0.5.0, and the number of commits after it. The tagged commit is
// version 0.5.0; seven commits later is 0.5.0-dev.7. The version code follows the same order (0.5.0 is 500000,
// 0.5.0-dev.7 is 500007), so a later build is always newer, as updates need, and the next release is newer than every
// build before it. Without a tag, as in a copy without git's history, it is 0.0.0.
fun git(vararg args: String): String? = runCatching {
    providers.exec {
        workingDir = rootDir
        commandLine("git", *args)
        isIgnoreExitValue = true
    }.standardOutput.asText.get().trim().ifEmpty { null }
}.getOrNull()

val lastTag: String? = git("describe", "--tags", "--abbrev=0", "--match", "v[0-9]*.[0-9]*.[0-9]*")
val releaseVersion: String = lastTag?.removePrefix("v") ?: "0.0.0"
val commitsSince: Int = git("rev-list", "--count", if (lastTag != null) "$lastTag..HEAD" else "HEAD")?.toIntOrNull() ?: 0
val appVersionCode: Int = releaseVersion.split('.').map(String::toInt).let { (major, minor, patch) ->
    require(minor < 100 && patch < 100) { "Version $releaseVersion does not fit in a version code" }
    major * 10_000_000 + minor * 100_000 + patch * 1_000 + commitsSince.coerceAtMost(999)
}

android {
    namespace = "dev.johboh.alarmclock"
    compileSdk {
        // The latest Compose needs 37.1 or later.
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "dev.johboh.alarmclock"
        // Android 11, the oldest version the app is tested on.
        minSdk = 30
        targetSdk = 37
        versionCode = maxOf(appVersionCode, 1)
        // Whether the app looks for newer versions on GitHub and installs them.
        buildConfigField("boolean", "UPDATES_ITSELF", "true")
        versionName = if (commitsSince == 0) releaseVersion else "$releaseVersion-dev.$commitsSince"
    }

    // Release signing comes from keystore.properties in the repository root, which is not
    // committed (see .gitignore). Without it, release builds are unsigned.
    val keystoreProperties = rootProject.file("keystore.properties")
        .takeIf { it.exists() }
        ?.let { file -> Properties().apply { file.inputStream().use { load(it) } } }
    signingConfigs {
        if (keystoreProperties != null) {
            create("release") {
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // For Google Play: ./gradlew bundlePlay. The same app and key, but updated by Google Play, see src/play.
        create("play") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
            buildConfigField("boolean", "UPDATES_ITSELF", "false")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

room {
    schemaDirectory("$projectDir/schemas")
}

// Every version is pinned here, so updates happen only when changed on purpose.
dependencies {
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.navigation:navigation-compose:2.10.2")

    // Compose: the versions of Compose BOM 2026.12.00, written out.
    implementation("androidx.compose.ui:ui:1.13.1")
    implementation("androidx.compose.ui:ui-tooling-preview:1.13.1")
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation("androidx.compose.material:material-icons-core:1.7.8")
    debugImplementation("androidx.compose.ui:ui-tooling:1.13.1")
    // Moving the alarms in the list by hand.
    implementation("sh.calvin.reorderable:reorderable:3.1.0")

    implementation("androidx.room:room-runtime:2.8.5")
    implementation("androidx.room:room-ktx:2.8.5")
    ksp("androidx.room:room-compiler:2.8.5")

    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("androidx.concurrent:concurrent-futures-ktx:1.3.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    testImplementation("com.squareup.okhttp3:mockwebserver3-junit4:5.5.1")
}
