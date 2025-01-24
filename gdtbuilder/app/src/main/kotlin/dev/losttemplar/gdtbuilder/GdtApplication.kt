package dev.losttemplar.gdtbuilder

import ghidra.GhidraApplicationLayout
import ghidra.GhidraClassLoader
import ghidra.GhidraJarApplicationLayout
import ghidra.framework.Application
import ghidra.framework.ApplicationConfiguration
import ghidra.framework.preferences.Preferences
import ghidra.util.Msg
import ghidra.util.UniversalIdGenerator
import ghidra.util.classfinder.ClassSearcher
import ghidra.util.exception.CancelledException
import java.io.IOException
import kotlin.system.exitProcess

private class GdtBuilderApplicationConfiguration : ApplicationConfiguration() {
    override fun initializeApplication() {
        super.initializeApplication()
        addUserJarAndPluginPathsToClasspath()
        monitor.message = "Performing class searching..."
        performClassSearching()
        monitor.message = "Done initializing"
    }

    private fun addUserJarAndPluginPathsToClasspath() {
        if (Application.inSingleJarMode()) {
            return
        }
        if (ClassLoader.getSystemClassLoader() !is GhidraClassLoader) {
            return
        }

        val loader = ClassLoader.getSystemClassLoader() as GhidraClassLoader
        for (path in Preferences.getPluginPaths()) {
            loader.addPath(path)
        }
    }

    private fun performClassSearching() {
        try {
            ClassSearcher.search(monitor)
        } catch (e: CancelledException) {
            Msg.debug(this, "Class searching unexpectedly cancelled.")
        }
    }
}

private fun getApplicationLayout(): GhidraApplicationLayout = try {
    GhidraApplicationLayout()
} catch (e: IOException) {
    GhidraJarApplicationLayout()
}

internal fun initializeGhidra() {
    try {
        Application.initializeApplication(getApplicationLayout(), GdtBuilderApplicationConfiguration())
    } catch (e: IOException) {
        e.printStackTrace()
        exitProcess(1)
    }
    UniversalIdGenerator.initialize();
}
