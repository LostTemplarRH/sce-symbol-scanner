import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask

plugins {
    id("buildlogic.kotlin-application-conventions")
    kotlin("plugin.serialization") version "2.0.0"
}

dependencies {
    implementation("com.github.ajalt.clikt:clikt:4.4.0")
    implementation("net.fornwall:jelf:0.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.0")
    implementation("org.apache.commons:commons-text")
    implementation(group="ch.qos.logback", name="logback-classic", version="1.4.14")
    implementation("io.github.oshai:kotlin-logging-jvm:5.1.4")
    //implementation(project(":utilities"))
}

tasks.named<KotlinCompilationTask<*>>("compileKotlin").configure {
    compilerOptions.freeCompilerArgs.add("-opt-in=kotlinx.serialization.ExperimentalSerializationApi")
    compilerOptions.freeCompilerArgs.add("-opt-in=kotlin.ExperimentalStdlibApi")
}

application {
    // Define the main class for the application.
    mainClass = "dev.losttemplar.symboldb.AppKt"
}

tasks.named<JavaExec>("run") {
    if (project.hasProperty("cwd")) {
        println("ABC")
        val cwd = project.properties["cwd"]!!
        workingDir(file(cwd))
    }
}