plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.office.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.inkwell.app"
        minSdk = 26
        targetSdk = 35
        versionCode = (findProperty("versionCode") as String?)?.toIntOrNull() ?: 1
        versionName = (findProperty("versionName") as String?) ?: "1.0.0"

        testInstrumentationRunner = "com.office.app.InkwellTestRunner"
        // Lets UI tests write screenshots that end up in build/outputs/connected_android_test_additional_output.
        testInstrumentationRunnerArguments["useTestStorageService"] = "true"
    }

    // Release signing comes from the environment (set by the release workflow from
    // repository secrets). Without it, release builds fall back to the debug key.
    val keystorePath = System.getenv("SIGNING_KEYSTORE_PATH")
    signingConfigs {
        if (!keystorePath.isNullOrBlank()) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("SIGNING_STORE_PASSWORD")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
            }
        }
        // Trial builds are signed with their own key, so they never replace the real app.
        val previewKeystore = System.getenv("PREVIEW_KEYSTORE_PATH")
        if (!previewKeystore.isNullOrBlank()) {
            create("preview") {
                storeFile = file(previewKeystore)
                storePassword = System.getenv("PREVIEW_STORE_PASSWORD")
                keyAlias = System.getenv("PREVIEW_KEY_ALIAS")
                keyPassword = System.getenv("PREVIEW_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
        // A trial build that installs next to the real app ("Inkwell Preview").
        create("preview") {
            initWith(getByName("release"))
            applicationIdSuffix = ".preview"
            versionNameSuffix = "-" + ((findProperty("previewLabel") as String?) ?: "preview")
            matchingFallbacks += "release"
            signingConfig = signingConfigs.findByName("preview") ?: signingConfigs.getByName("debug")
        }
    }

    // Two builds from the same code. Each has its own `Flavor` object (app/src/foss, app/src/play).
    // - foss: the open-source build for GitHub and Zapstore. No Google libraries, no network access.
    // - play: the Google Play build. Adds Google's document scanner, text recognition and review card.
    flavorDimensions += "distribution"
    productFlavors {
        create("foss") {
            dimension = "distribution"
            // Tesseract's native code: phones (64 and 32 bit ARM) and 64-bit Intel (Chromebooks, emulators).
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        }
        create("play") { dimension = "distribution" }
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
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.systemProperty("robolectric.graphicsMode", "NATIVE")
                it.systemProperty("robolectric.pixelCopyRenderMode", "hardware")
                it.maxHeapSize = "3g"
                // The screen previews are heavy; a fresh JVM every few classes keeps them from slowing to a timeout.
                it.forkEvery = 5
                // Extra local files to render in the screen previews (never committed).
                it.systemProperty("screens.extra", (findProperty("screensExtra") as String?).orEmpty())
            }
        }
    }

    androidResources {
        @Suppress("UnstableApiUsage")
        generateLocaleConfig = true
    }

    // UI tests reuse the realistic fixtures from the core tests (scripts/make_fixtures.py).
    sourceSets["androidTest"].assets.srcDir("../core/src/test/resources")

    packaging {
        resources {
            excludes += setOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*")
        }
        // Compressed native code (Tesseract in the open-source build) keeps the download smaller.
        jniLibs { useLegacyPackaging = true }
    }
}

dependencies {
    implementation(project(":core"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.input.motionprediction)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)
    implementation(libs.androidx.documentfile)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.pdfbox.android)

    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)

    // Open-source build only: Tesseract OCR.
    "fossImplementation"(libs.tesseract4android)

    // Google Play build only.
    "playImplementation"(libs.mlkit.document.scanner)
    "playImplementation"(libs.mlkit.text.recognition)
    "playImplementation"(libs.play.review)
    "playImplementation"(libs.kotlinx.coroutines.play.services)

    // Screen previews rendered on the JVM (./gradlew :app:testFossDebugUnitTest --tests '*ScreensPreview*').
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.ui.test.junit4)
    testImplementation(libs.androidx.test.ext.junit)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.storage)
    androidTestImplementation(libs.androidx.test.espresso.intents)
    androidTestUtil(libs.androidx.test.services)
}
