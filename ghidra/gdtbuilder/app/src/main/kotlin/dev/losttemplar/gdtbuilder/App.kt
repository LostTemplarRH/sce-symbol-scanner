package dev.losttemplar.gdtbuilder

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required
import com.github.ajalt.clikt.parameters.types.file
import com.github.ajalt.clikt.parameters.types.path
import dev.losttemplar.gdtbuilder.types.*
import ghidra.program.model.data.FileDataTypeManager
import ghidra.program.model.data.StandAloneDataTypeManager
import ghidra.program.model.lang.CompilerSpec
import ghidra.program.model.lang.CompilerSpecID
import ghidra.program.model.lang.Language
import ghidra.program.model.lang.LanguageID
import ghidra.program.util.DefaultLanguageService
import ghidra.util.task.ConsoleTaskMonitor
import java.io.File
import java.nio.file.Path

private fun ensureNewFile(path: Path): File {
    val f: File = path.toAbsolutePath().toFile()
    f.parentFile.mkdirs()
    if (f.exists()) f.delete()
    return f
}

class Cli : CliktCommand() {
    override fun run() {
        initializeGhidra()
    }
}

class Import : CliktCommand() {
    private val output by option("-o", "--output").path(canBeDir = false).required()
    private val input by argument().file(mustExist = true)

    override fun run() {
        val types = decodeJsonFromStream(input.inputStream())
        val manager = TypeManager(types)
        val dtm = FileDataTypeManager.createFileArchive(ensureNewFile(output));
        val language = DefaultLanguageService.getLanguageService().getLanguage(LanguageID("r5900:LE:32:default"));
        dtm.setProgramArchitecture(
            language,
            CompilerSpecID("default"),
            StandAloneDataTypeManager.LanguageUpdateOption.CLEAR,
            ConsoleTaskMonitor()
        )
        println("short: %d".format(dtm.dataOrganization.shortSize))
        println("int: %d".format(dtm.dataOrganization.integerSize))
        println("long: %d".format(dtm.dataOrganization.longSize))
        println("longlong: %d".format(dtm.dataOrganization.longLongSize))
        val builder = GdtBuilder(dtm)
        builder.import(manager)
        dtm.save()
        dtm.close()
    }
}

class List : CliktCommand() {
    private val input by argument().file(mustExist = true)

    override fun run() {
        val dtm = FileDataTypeManager.openFileArchive(input, false)
        println("Warning: %s".format(dtm.warning))
        val lister = GdtLister(dtm)
        lister.execute()
        dtm.close()
    }
}

fun main(args: Array<String>) = Cli().subcommands(Import(), List()).main(args)
