import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask

plugins {
    id("buildlogic.kotlin-library-conventions")
    kotlin("plugin.serialization") version "2.0.0"
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.0")
    implementation("org.apache.commons:commons-text")
    implementation(group="ch.qos.logback", name="logback-classic", version="1.4.14")
    implementation("io.github.oshai:kotlin-logging-jvm:5.1.4")
}

tasks.named<KotlinCompilationTask<*>>("compileKotlin").configure {
    compilerOptions.freeCompilerArgs.add("-opt-in=kotlinx.serialization.ExperimentalSerializationApi")
    compilerOptions.freeCompilerArgs.add("-opt-in=kotlin.ExperimentalStdlibApi")
}
