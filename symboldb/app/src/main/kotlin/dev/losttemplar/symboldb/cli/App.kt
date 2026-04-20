package dev.losttemplar.symboldb.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required
import com.github.ajalt.clikt.parameters.types.file
import com.github.ajalt.clikt.parameters.types.path
import net.fornwall.jelf.ElfFile
import net.fornwall.jelf.ElfSectionHeader

import dev.losttemplar.symboldb.ProgramMemory
import dev.losttemplar.symboldb.getUIntAt
import dev.losttemplar.symboldb.Symbol
import dev.losttemplar.symboldb.SymbolDatabase
import dev.losttemplar.symboldb.SymbolScanner
import dev.losttemplar.symboldb.ScanResult
import dev.losttemplar.symboldb.LibraryVersionScanner
import java.io.Writer

class Cli : CliktCommand() {
    override fun run() {}
}

class BytesMemory(private val bytes: ByteArray, val startOffset: UInt) : ProgramMemory {
    override fun readWord(offset: UInt): UInt {
        return bytes.getUIntAt(offset.toInt())
    }

    override fun extract(offset: UInt, size: UInt): ByteArray {
        return bytes.copyOfRange(offset.toInt(), (offset + size).toInt())
    }

    override fun size(): UInt {
        return bytes.size.toUInt()
    }

    override fun toOffset(address: UInt): UInt = address - startOffset
    override fun toAddress(offset: UInt): UInt = offset + startOffset
    override fun isNotExecutable(address: UInt): Boolean = address < startOffset || address >= address + size()
    override fun getStart(): UInt = 0u
    override fun getEnd(): UInt = size()
}

data class SymbolInfo(
    val name: String,
    val actualSize: UInt,
    val symbol: Symbol?,
)

data class SymbolEntry(
    val address: UInt,
    val resolved: Boolean,
    val symbols: List<SymbolInfo>,
)

/*
fun dumpByLibrary(result: ScanResult) {
    val resolved = result.resolved.entries.map {
        SymbolEntry(
            it.key, true, listOf(
                SymbolInfo(
                    it.value.symbol.name, it.value.actualSize, it.value.symbol
                )
            )
        )
    }
    val unresolved = result.unresolved.entries.map {
        SymbolEntry(it.key, false, it.value.map { u ->
            SymbolInfo(u.symbol.name, u.actualSize, u.symbol)
        })
    }
    val weaklyResolved = result.weaklyResolved.entries.map {
        SymbolEntry(it.key, true, it.value.map { u ->
            SymbolInfo(u.symbol.name, u.actualSize, u.symbol)
        })
    }
    val unknown = result.unknownVariants.entries.map {
        SymbolEntry(
            it.key, false, listOf(SymbolInfo(it.value.name, it.value.actualSize, null))
        )
    }

    val entries = (resolved + unresolved + unknown + weaklyResolved).sortedBy { it.address }

    val libraries = mutableListOf<Pair<String, MutableList<Pair<UInt, SymbolEntry>>>>()
    for (entry in entries) {
        val library: String = if (entry.resolved) {
            entry.symbols.first().symbol!!.library
        } else if (entry.symbols.count() > 1) {
            "unknown"
        } else {
            "unknown"
        }

        if (libraries.isNotEmpty()) {
            if (library == libraries.last().first) {
                libraries.last().second.add(Pair(entry.address, entry))
                continue
            }
        }
        libraries.add(Pair(library, mutableListOf(Pair(entry.address, entry))))
        continue
    }

    for ((library, symbols) in libraries) {
        println("%s: %d symbols".format(library, symbols.count()))
        for ((address, entry) in symbols) {
            if (entry.symbols.isNotEmpty()) {
                println("  %06X: %s".format(address.toLong(), entry.symbols.joinToString(", ") { it.name }))
            }
        }
    }
}
*/

class Scan : CliktCommand() {
    private val database by option("-d", "--database").path(mustExist = true, canBeFile = false)
    private val output by option("-o", "--output").path(canBeDir = false)
    private val logFile by option("-l", "--log-file").path(canBeDir = false)
    private val input by argument().file(mustExist = true)

    override fun run() {
        val symbolDB =
            database?.let { SymbolDatabase(database!!) } ?: SymbolDatabase.fromResource(Scan::class.java, "");
        val scanner = SymbolScanner(symbolDB)
        val elf = ElfFile.from(input)
        var scanResult: ScanResult? = null
        for (i in 0..<elf.e_shnum) {
            val section = elf.getSection(i)
            if (section.header.sh_type == ElfSectionHeader.SHT_PROGBITS && section.header.sh_size > 0) {
                //println("Scanning section main with size %d...".format(section.header.sh_size))
                val memory = BytesMemory(section.data, section.header.sh_addr.toUInt())
                val libraryVersions = LibraryVersionScanner().scan(section.data)
                scanResult = scanner.scan(memory, libraryVersions)
                break
            }
        }

        //dumpByLibrary(scanResult!!)
        var out: Writer = System.out.writer();
        if (output != null) {
            println("Writing to $output")
            val file = output!!.toFile()
            // Ensure the file exists
            if (!file.exists()) {
                file.createNewFile()
            }
            out = file.bufferedWriter()
        }
        val resolved = scanResult!!.resolved.flatMap { (key, values) -> values.map { value -> key to value } }
        //scanResult.weaklyResolved.forEach { resolved.addAll(it.value.map { v -> Pair(it.key, v) }) }
        val sortedList = resolved.sortedBy { it.first }
        for ((address, symbol) in sortedList) {
            out.write(
                "%08X,%s,%d,%s,%s,%08x".format(
                    address.toLong(),
                    symbol.symbol.name,
                    symbol.symbol.size.toLong(),
                    symbol.symbol.library,
                    symbol.symbol.hash.toHexString(),
                    symbol.symbol.variantHash.toLong()
                )
            )
            out.write(System.lineSeparator())
        }
        out.close()
    }
}

fun main(args: Array<String>) = Cli().subcommands(Scan()).main(args)
