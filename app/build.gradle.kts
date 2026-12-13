plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystore: String? = System.getenv("KEYSTORE_FILE")

android {
    namespace = "com.akshat2482.northstar"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.akshat2482.northstar"
        minSdk = 26
        targetSdk = 36
        // Play needs a higher number on every upload.
        versionCode = System.getenv("GITHUB_RUN_NUMBER")?.toInt() ?: 1
        versionName = "1.0.${System.getenv("GITHUB_RUN_NUMBER") ?: "0"}"
        // Phones are 64-bit ARM; leaving out the other chip types keeps the app far smaller.
        ndk { abiFilters += "arm64-v8a" }
        buildConfigField("String", "MAPBOX_TOKEN", "\"${System.getenv("MAPBOX_TOKEN") ?: ""}\"")
    }

    signingConfigs {
        if (keystore != null) create("release") {
            storeFile = file(keystore)
            storePassword = System.getenv("KEYSTORE_PASSWORD")
            keyAlias = "northstar"
            keyPassword = System.getenv("KEYSTORE_PASSWORD")
        }
    }

    buildTypes {
        // A fixed key lets each new build install over the last one (needed for Obtainium updates).
        debug { if (keystore != null) signingConfig = signingConfigs.getByName("release") }
        release {
            isMinifyEnabled = false
            if (keystore != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    buildFeatures { buildConfig = true }
    // The car model is stored as-is so it loads without being unpacked first.
    androidResources { noCompress += "glb" }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.car.app:app:1.4.0")
    implementation("androidx.car.app:app-projected:1.4.0")
    implementation("com.mapbox.maps:android-ndk27:11.36.1")
    // Draws the 3D car model (Android Auto garage view).
    implementation("com.google.android.filament:filament-android:1.51.0")
    implementation("com.google.android.filament:gltfio-android:1.51.0")
    implementation("com.google.android.filament:filament-utils-android:1.51.0")
    testImplementation("junit:junit:4.13.2")
}
