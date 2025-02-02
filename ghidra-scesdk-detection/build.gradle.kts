/* ###
 * IP: GHIDRA
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * 
 *      http://www.apache.org/licenses/LICENSE-2.0
 * 
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
// Builds a Ghidra Extension for a given Ghidra installation.
//
// An absolute path to the Ghidra installation directory must be supplied either by setting the 
// GHIDRA_INSTALL_DIR environment variable or Gradle project property:
//
//     > export GHIDRA_INSTALL_DIR=<Absolute path to Ghidra> 
//     > gradle
//
//         or
//
//     > gradle -PGHIDRA_INSTALL_DIR=<Absolute path to Ghidra>
//
// Gradle should be invoked from the directory of the project to build.  Please see the
// application.gradle.version property in <GHIDRA_INSTALL_DIR>/Ghidra/application.properties
// for the correction version of Gradle to use for the Ghidra installation you specify.

import kotlin.io.path.Path
import kotlin.io.path.div
import org.codehaus.groovy.runtime.ProcessGroovyMethods
import kotlin.io.path.absolute

fun String.execute(): Process = ProcessGroovyMethods.execute(this)
fun Process.text(): String = ProcessGroovyMethods.getText(this)

plugins {
    //kotlin("jvm") version "2.1.0"
    id("buildlogic.kotlin-common-conventions")
}

val ghidraInstallDir = if (System.getenv("GHIDRA_INSTALL_DIR") != null) {
    Path(System.getenv("GHIDRA_INSTALL_DIR")!!)
} else if (project.hasProperty("GHIDRA_INSTALL_DIR")) {
    Path(project.properties["GHIDRA_INSTALL_DIR"]!! as String)
} else {
    throw GradleException("GHIDRA_INSTALL_DIR is not defined!")
}

apply(from = ghidraInstallDir / "support/buildExtension.gradle")

val ghidraUserDir = if (System.getenv("GHIDRA_USER_DIR") != null) {
    Path(System.getenv("GHIDRA_USER_DIR")!!)
} else if (project.hasProperty("GHIDRA_USER_DIR")) {
    Path(project.properties["GHIDRA_USER_DIR"]!! as String)
} else {
    throw GradleException("GHIDRA_USER_DIR is not defined!")
}

val typesJson = Path(rootProject.projectDir.path) / "scesdk/ps2/types.json"

dependencies {
    implementation(fileTree(ghidraInstallDir / "Ghidra/Framework") { include("**/*.jar") })
    implementation(fileTree(ghidraInstallDir / "Ghidra/Features") { include("**/*.jar") })
    implementation("org.jetbrains:annotations:26.0.1")
    implementation(project(":symboldb:lib"))
    runtimeOnly("org.apache.logging.log4j:log4j-slf4j18-impl:2.17.1") {
        exclude("org.apache.logging.log4j", "log4j-api")
        exclude("org.apache.logging.log4j", "log4j-core")
    }
}

repositories {
    mavenCentral()
}

project.logger.info("Using Ghidra installed at {}", ghidraInstallDir)
val ghidraExtensionsDir = ghidraUserDir / Path("Extensions/")
project.logger.info("Installing to {}", ghidraExtensionsDir)

tasks {
    register<Copy>("unzip") {
        val buildExtension by named<Zip>("buildExtension")
        from(zipTree(buildExtension.archiveFile))
        into(Path("bin/"))
    }

    register<Copy>("ghidraInstall") {
        val buildExtension by named<Zip>("buildExtension")
        from(zipTree(buildExtension.archiveFile))
        into(ghidraExtensionsDir)
    }

    register<JavaExec>("makeGdts") {
        group = "data"
        description = "Generate a Ghidra GDT type database file for the PS2 SDK"
        dependsOn(":gdtbuilder:app:jar")
        val run = project(":gdtbuilder:app").tasks.named<JavaExec>("run").get()
        classpath = run.classpath
        mainClass = run.mainClass
        inputs.files(typesJson)
        val destination = Path(project.projectDir.path) / "data/ps2sdk.gdt"
        outputs.files(destination)
        args = listOf("import", "--output", destination.toString(), typesJson.toString())
    }

    /*
    register("ghidra", JavaExec::class) {
        classpath(files("bin/ghidra_plugin/lib", ghidraInstallDir / "Ghidra/Framework/Utility/lib/Utility.jar"))
        val lsArgs =
            "java -cp $ghidraInstallDir/support/LaunchSupport.jar LaunchSupport $ghidraInstallDir -vmargs".execute()
                .text().trim().split(' ', '\n', '\r')
        val debugLog4j = Path("debug.log4j.xml").absolute()
        val debugArgs = listOf(
            "-Djava.system.class.loader=ghidra.GhidraClassLoader",
            "-Dlog4j.configurationFile=$debugLog4j",
            "-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:18001"
        )
        project.logger.debug("LaunchSupport arguments: {}", lsArgs.joinToString(" "))
        project.logger.debug("Debug arguments: {}", debugArgs.joinToString(" "))
        jvmArgs(lsArgs + debugArgs)
        mainClass.set("ghidra.Ghidra")
        args("ghidra.GhidraRun")
        dependsOn("unzip")
    }
    */

    named<Zip>("buildExtension") {
        exclude(".idea/**")
        exclude(".kotlin/**")
        exclude(".gradle/**")
        exclude("gradle/**")
    }
}

