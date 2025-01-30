import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask

plugins {
    id("buildlogic.kotlin-application-conventions")
    kotlin("plugin.serialization") version "2.0.0"
}

dependencies {
    implementation("net.fornwall:jelf:0.9.0")
    implementation("com.github.ajalt.clikt:clikt:4.4.0")
    implementation(group="ch.qos.logback", name="logback-classic", version="1.4.14")
    implementation(project(":symboldb:lib"))
}

application {
    mainClass = "dev.losttemplar.symboldb.cli.AppKt"
}

tasks.named<KotlinCompilationTask<*>>("compileKotlin").configure {
    compilerOptions.freeCompilerArgs.add("-opt-in=kotlinx.serialization.ExperimentalSerializationApi")
    compilerOptions.freeCompilerArgs.add("-opt-in=kotlin.ExperimentalStdlibApi")
}

tasks.named<JavaExec>("run") {
    if (project.hasProperty("cwd")) {
        println("ABC")
        val cwd = project.properties["cwd"]!!
        workingDir(file(cwd))
    }
}
