plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.sae.speech"
    compileSdk = 35

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.documentfile)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Prebuilt Sherpa-ONNX Android runtime (com.k2fsa.sherpa.onnx + JNI native libs)
    implementation("com.bihe0832.android:lib-sherpa-onnx:8.6.10")

    // Optional local drop-in override for custom sherpa-onnx-*.aar
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar", "*.jar"))))
}
