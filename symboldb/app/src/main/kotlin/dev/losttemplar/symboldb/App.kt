package dev.losttemplar.symboldb

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required
import com.github.ajalt.clikt.parameters.types.file
import com.github.ajalt.clikt.parameters.types.path
import net.fornwall.jelf.ElfFile
import net.fornwall.jelf.ElfSectionHeader
import java.io.File
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.div

class Cli : CliktCommand() {
    override fun run() {}
}


interface ProgramMemory {
    fun readWord(offset: UInt): UInt
    fun extract(offset: UInt, size: UInt): ByteArray
    fun size(): UInt
    fun toOffset(address: UInt): UInt
    fun toAddress(offset: UInt): UInt
    fun isNotExecutable(address: UInt): Boolean
}

fun ByteArray.getUIntAt(index: Int): UInt {
    require(index >= 0 && index + 4 <= this.size) { "Index out of bounds for UInt" }
    return ((this[index].toUInt() and 0xFFu) or
            ((this[index + 1].toUInt() and 0xFFu) shl 8) or
            ((this[index + 2].toUInt() and 0xFFu) shl 16) or
            ((this[index + 3].toUInt() and 0xFFu) shl 24))
}

fun ByteArray.setUIntAt(index: Int, value: UInt) {
    require(index >= 0 && index + 4 <= this.size) { "Index out of bounds for UInt" }
    this[index] = (value and 0xFFu).toByte()
    this[index + 1] = ((value shr 8) and 0xFFu).toByte()
    this[index + 2] = ((value shr 16) and 0xFFu).toByte()
    this[index + 3] = ((value shr 24) and 0xFFu).toByte()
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

fun dumpByLibrary(result: ScanResult) {
    val resolved =
        result.resolved.entries.map {
            SymbolEntry(
                it.key,
                true,
                listOf(
                    SymbolInfo(
                        it.value.symbol.name,
                        it.value.actualSize,
                        it.value.symbol
                    )
                )
            )
        }
    val unresolved = result.unresolved.entries.map {
        SymbolEntry(
            it.key,
            false,
            it.value.map { u ->
                SymbolInfo(u.symbol.name, u.actualSize, u.symbol)
            }
        )
    }
    val unknown = result.unknownVariants.entries.map {
        SymbolEntry(
            it.key, false, listOf(SymbolInfo(it.value.name, it.value.actualSize, null))
        )
    }

    val entries = (resolved + unresolved + unknown).sortedBy { it.address }

    val libraries = mutableListOf<Pair<String, MutableList<Pair<UInt, SymbolEntry>>>>()
    for (entry in entries) {
        //assert(libraries.isEmpty() || entry.address == libraries.last().second.last().first + libraries.last().second.last().second.actualSize)
        //println("%06X".format(entry.address.toLong()))
        val library: String =
            if (entry.resolved) {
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

class Scan : CliktCommand() {
    private val output by option("-o", "--output").path(canBeFile = false)
    private val game by option("-g", "--game")
    private val database by option("-d", "--database").path(mustExist = true, canBeFile = false).required()
    private val input by argument().file(mustExist = true)

    override fun run() {
        val symbolDB = SymbolDatabase(database)
        val scanner = SymbolScanner(symbolDB)
        val elf = ElfFile.from(input)
        var scanResult: ScanResult? = null
        for (i in 0..<elf.e_shnum) {
            val section = elf.getSection(i)
            if (section.header.sh_type == ElfSectionHeader.SHT_PROGBITS && section.header.sh_size > 0) {
                println("Scanning section main with size %d...".format(section.header.sh_size))
                val memory = BytesMemory(section.data, section.header.sh_addr.toUInt())
                val libraryVersions = LibraryVersionScanner().scan(section.data)
                scanResult = scanner.scan(memory, libraryVersions)
                break
            }
        }

        dumpByLibrary(scanResult!!)

        /*
        val outputPath: Path = output?.toAbsolutePath() ?: Paths.get("").toAbsolutePath()
        val outputName = (game ?: input.nameWithoutExtension) + ".csv"
        val outputFilePath = outputPath / outputName
        println("Writing to $outputFilePath")
        val file = outputFilePath.toFile()
        // Ensure the file exists
        if (!file.exists()) {
            file.createNewFile()
        }
        val out = file.bufferedWriter()
        val sortedList = scanResult!!.resolved.toList().sortedBy { it.first }.toList()
        for ((address, symbol) in sortedList.sortedBy { it.first }) {
            out.write(
                "%06X,%s,%s,%s".format(
                    address.toLong(),
                    symbol.name,
                    symbol.library,
                    symbol.hash.toHexString()
                )
            )
            out.newLine()
        }
        out.close()
        }
        */
    }
}

fun main(args: Array<String>) = Cli().subcommands(Scan()).main(args)
