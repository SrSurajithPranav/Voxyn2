plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.voxyn"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.voxyn"
        minSdk = 26
        targetSdk = 34
        versionCode = 21
        versionName = "1.0.20"
        buildConfigField("String", "CLAUDE_API_KEY", "\"\"")
        ndk {
            // The user's device is ARM64; shipping only arm64 keeps the APK small
            // (sherpa-onnx + onnxruntime + Vosk native libs are ~60 MB per ABI).
            abiFilters += listOf("arm64-v8a")
        }
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("powerUser") {
            dimension = "distribution"
            buildConfigField("boolean", "PLAY_SAFE_DISTRIBUTION", "false")
            buildConfigField("boolean", "DIRECT_SMS_ALLOWED", "true")
            buildConfigField("boolean", "ALLOW_EXTERNAL_STORAGE_BACKUP", "true")
        }
        create("playSafe") {
            dimension = "distribution"
            buildConfigField("boolean", "PLAY_SAFE_DISTRIBUTION", "true")
            buildConfigField("boolean", "DIRECT_SMS_ALLOWED", "false")
            buildConfigField("boolean", "ALLOW_EXTERNAL_STORAGE_BACKUP", "false")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.11"
    }
}

dependencies {

    implementation(platform(libs.androidx.compose.bom))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)

    implementation(libs.androidx.material3)

    implementation(libs.koin.android)
    implementation(libs.koin.androidx.compose)

    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.androidx.datastore.preferences)

    // Offline wake-word (Vosk)
    implementation("com.alphacephei:vosk-android:0.3.75")

    // On-device LLM (MediaPipe GenAI) — local conversational AI
    implementation(libs.mediapipe.genai)

    // Command STT (sherpa-onnx + NVIDIA Parakeet-TDT 0.6B v3 INT8)
    implementation(libs.sherpa.onnx)

    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)

    testImplementation("junit:junit:4.13.2")
}
