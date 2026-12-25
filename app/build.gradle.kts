import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("io.github.takahirom.roborazzi")
}

// Release signing lives outside the repo: ~/.config/grabador/signing.properties
// (storeFile, storePassword, keyAlias, keyPassword). Without it, release falls back to the debug key.
val signingProps = Properties().apply {
    File(System.getProperty("user.home"), ".config/grabador/signing.properties")
        .takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "app.grabador"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.grabador"
        minSdk = 31
        targetSdk = 36
        versionCode = 48
        versionName = "2.0.3"
        ndk { abiFilters += "arm64-v8a" } // the only native lib is Compose's path helper; the phone is arm64
    }

    signingConfigs {
        if (signingProps.isNotEmpty()) {
            create("release") {
                storeFile = file(signingProps.getProperty("storeFile"))
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            vcsInfo.include = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

    androidResources { localeFilters += "es" } // Spanish-only UI: drops the libraries' other translations

    buildFeatures { compose = true }

    // read by build tools, the debugger and kotlin-reflect, never by the app; META-INF/services stays (coroutines finds its main thread there)
    packaging.resources.excludes += setOf(
        "META-INF/*.version", "META-INF/androidx/**", "**/*.kotlin_builtins", "DebugProbesKt.bin", "kotlin-tooling-metadata.json",
    )

    testOptions {
        unitTests.isIncludeAndroidResources = true
        // one JVM per test class: Robolectric Compose tests that share a JVM with a class run before them (a dialog left open, another device config) wait 60 s for an idle that never comes, depending on the order Gradle picks
        unitTests.all {
            it.forkEvery = 1
            // those JVMs run side by side, one per core up to four, so CI does not pay them one after another
            it.maxParallelForks = Runtime.getRuntime().availableProcessors().coerceAtMost(4)
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.work:work-runtime:2.10.1")

    // Screenshots of every screen state (src/test): ./gradlew :app:recordRoborazziDebug
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("org.conscrypt:conscrypt-openjdk-uber:2.5.2") // already there through Robolectric: a TLS exporter for the pairing tests, which the JDK has not
    testImplementation("androidx.test:core:1.6.1")
    testImplementation(platform("androidx.compose:compose-bom:2024.10.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.60.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.60.0")
}
