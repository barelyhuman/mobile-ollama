plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

fun betaSecret(name: String): String? =
    (System.getenv(name) ?: providers.gradleProperty(name).orNull)?.takeIf { it.isNotBlank() }

android {
    namespace = "com.barelyhuman.kamal"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.barelyhuman.kamal"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }

    // One fixed debug key, so every build (local or CI) has the same signature and installs over the last one.
    // Debug keys are public by design; a release build needs its own private key that is never committed.
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        // Pre-release (beta) key. Its secrets come from the environment or ~/.gradle/gradle.properties, never from the
        // repo: KAMAL_BETA_STORE_FILE, KAMAL_BETA_STORE_PASSWORD, KAMAL_BETA_KEY_ALIAS, KAMAL_BETA_KEY_PASSWORD.
        // Create the keystore with scripts/make-beta-keystore.sh.
        create("beta") {
            val storePath = betaSecret("KAMAL_BETA_STORE_FILE")
            if (storePath != null) {
                storeFile = file(storePath)
                storePassword = betaSecret("KAMAL_BETA_STORE_PASSWORD")
                keyAlias = betaSecret("KAMAL_BETA_KEY_ALIAS") ?: "kamal-beta"
                keyPassword = betaSecret("KAMAL_BETA_KEY_PASSWORD") ?: storePassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
        // A release-like build for beta testers, signed with the beta key so updates install over each other.
        create("beta") {
            initWith(getByName("release"))
            versionNameSuffix = "-beta"
            matchingFallbacks += "release"
            signingConfig = signingConfigs.getByName("beta")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true // the crash report includes the app version
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            // Robolectric downloads the Android framework jar (about 150 MB) when tests run. Maven Central rate-limits
            // shared CI machines (HTTP 429), so fetch it from Google's mirror of Maven Central instead.
            it.systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2")
            it.systemProperty("robolectric.dependency.repo.id", "central-mirror")
            // Compose UI tests under Robolectric are memory hungry and the suite is large; the 512 MB default ran out.
            it.maxHeapSize = "2g"
        }
    }
    lint {
        warningsAsErrors = false
        abortOnError = true
    }
}

evaluationDependsOn(":runner") // its distTar task must exist before this file looks it up

// The runner program ships inside the app: setup uploads it over SSH, so the remote machine downloads nothing.
val runnerTar = project(":runner").tasks.named<Tar>("distTar")
val copyRunnerDist by tasks.registering(Copy::class) {
    // Not "*.gz": Android's asset packaging strips that suffix and unpacks the file, so the app could not find it.
    from(runnerTar.flatMap { it.archiveFile }) { rename { "runner-dist.bin" } }
    into(layout.buildDirectory.dir("generated/runnerAssets"))
}
android.sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("generated/runnerAssets"))
// Release-like variants (beta) also run lint-vital, which reads the same asset folder.
tasks.configureEach {
    if ((name.startsWith("merge") && name.endsWith("Assets")) || name.contains("lintvital", ignoreCase = true)) dependsOn(copyRunnerDist)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(project(":agent"))
    implementation(project(":bootstrap"))
    implementation(libs.kotlinx.coroutines.android)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(project(":runner")) // a real runner for the remote-workspace tests
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}

// Fail early with a clear message instead of an opaque signing error, and never fall back to the debug key:
// a beta signed with the wrong key could not be updated by the real one.
tasks.configureEach {
    if (name.endsWith("BetaBuild") || name == "assembleBeta" || name == "packageBeta" || name == "validateSigningBeta") {
        doFirst {
            check(betaSecret("KAMAL_BETA_STORE_FILE") != null && betaSecret("KAMAL_BETA_STORE_PASSWORD") != null) {
                "Beta signing is not configured. Run scripts/make-beta-keystore.sh, then see docs/BETA.md."
            }
        }
    }
}
