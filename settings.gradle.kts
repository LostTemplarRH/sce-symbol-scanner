pluginManagement {
    includeBuild("build-logic")
}

plugins {
    // Apply the foojay-resolver plugin to allow automatic download of JDKs
    id("org.gradle.toolchains.foojay-resolver-convention") version "0.8.0"
}

rootProject.name = "scesdk-detection"
include("symboldb:lib")
include("symboldb:app")
include("gdtbuilder:types")
include("gdtbuilder:app")
include("ghidra-scesdk-detection")
