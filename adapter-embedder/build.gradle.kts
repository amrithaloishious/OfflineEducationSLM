plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.education.offlineslm.adapters.embedder"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        minSdk = 24
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(project(":contracts"))
    implementation(libs.androidx.core.ktx)
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.21.0")
    implementation("ai.djl.huggingface:tokenizers:0.32.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    testImplementation(libs.junit)
}
