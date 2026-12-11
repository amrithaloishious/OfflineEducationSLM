plugins {
    id("java-library")
    alias(libs.plugins.jetbrains.kotlin.jvm)
}
java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}
kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11
    }
}

dependencies {
    implementation(project(":contracts"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    testImplementation(libs.junit)
    testImplementation(kotlin("test-junit"))
}

tasks.register<JavaExec>("runEval") {
    group = "verification"
    description = "Run the minimal evaluation CLI against the golden JSONL"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("eval.EvalCli")
}
