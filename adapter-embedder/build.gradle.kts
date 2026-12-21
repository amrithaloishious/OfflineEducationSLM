import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

plugins {
    alias(libs.plugins.android.library)
}

abstract class CopyCppSharedLibTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val sourceLib: RegularFileProperty

    @get:Input
    abstract val abiName: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copyLib() {
        val outDir = outputDir.get().asFile
        outDir.deleteRecursively()
        val dst = outDir.resolve("${abiName.get()}/libc++_shared.so")
        dst.parentFile.mkdirs()
        sourceLib.get().asFile.copyTo(dst, overwrite = true)
    }
}

android {
    namespace = "com.education.offlineslm.adapters.embedder"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        minSdk = 24

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

}

androidComponents {
    onVariants { variant ->
        val taskProvider = tasks.register<CopyCppSharedLibTask>(
            "copyCppSharedLib${variant.name.replaceFirstChar { it.uppercase() }}"
        ) {
            abiName.set("arm64-v8a")
            sourceLib.set(
                androidComponents.sdkComponents.sdkDirectory.map { sdkDir ->
                    val ndkBase = sdkDir.asFile.resolve("ndk")
                    val ndkRoot = ndkBase.listFiles()
                        ?.filter { it.isDirectory && it.resolve("toolchains/llvm/prebuilt").isDirectory }
                        ?.maxByOrNull { it.name }
                        ?: sdkDir.asFile.resolve("ndk-bundle").takeIf { it.isDirectory }
                        ?: error("Android NDK not found under ${ndkBase.absolutePath}")
                    val prebuiltRoot = ndkRoot.resolve("toolchains/llvm/prebuilt")
                    val hostDir = prebuiltRoot.listFiles()?.firstOrNull { it.isDirectory }
                        ?: error("NDK LLVM prebuilt directory missing under ${prebuiltRoot.absolutePath}")
                    val soFile = hostDir.resolve("sysroot/usr/lib/aarch64-linux-android/libc++_shared.so")
                    require(soFile.exists()) { "libc++_shared.so not found at ${soFile.absolutePath}" }
                    sdkDir.file(soFile.relativeTo(sdkDir.asFile).path)
                }
            )
        }
        variant.sources.jniLibs?.addGeneratedSourceDirectory(
            taskProvider,
            CopyCppSharedLibTask::outputDir
        )
    }
}

dependencies {
    implementation(project(":contracts"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    implementation("ai.djl.huggingface:tokenizers:0.33.0")
    implementation("ai.djl.android:tokenizer-native:0.33.0")
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}