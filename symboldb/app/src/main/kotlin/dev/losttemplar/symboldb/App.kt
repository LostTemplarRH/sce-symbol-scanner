package dev.losttemplar.symboldb

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required
import com.github.ajalt.clikt.parameters.types.file
import com.github.ajalt.clikt.parameters.types.path
import net.fornwall.jelf.ElfFile

class Cli : CliktCommand() {
    override fun run() {}
}


interface ProgramMemory {
    fun readWord(offset: UInt): UInt
    fun extract(offset: UInt, size: UInt): ByteArray
    fun size(): UInt
    fun toOffset(address: UInt): UInt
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

class BytesMemory(private val bytes: ByteArray) : ProgramMemory {
    override fun readWord(offset: UInt): UInt {
        return bytes.getUIntAt(offset.toInt())
    }

    override fun extract(offset: UInt, size: UInt): ByteArray {
        return bytes.copyOfRange(offset.toInt(), (offset + size).toInt())
    }

    override fun size(): UInt {
        return bytes.size.toUInt()
    }

    override fun toOffset(address: UInt): UInt {
        return address - 0x100000u
    }
}

class Scan : CliktCommand() {
    private val database by option("-d", "--database").path(mustExist = true, canBeFile = false).required()
    private val input by argument().file(mustExist = true)

    override fun run() {
        val symbolDB = SymbolDatabase(database)
        val elf = ElfFile.from(input)
        for (i in 0..<elf.e_shnum) {
            val section = elf.getSection(i)
            println(section.header.name)
            if (section.header.name == "main") {
                println("Scanning section main...")
                val memory = BytesMemory(section.data)
                // 9219: 001081e8   484 FUNC    GLOBAL DEFAULT    4 sceGsSetDefDrawEnv
                var offset = memory.toOffset(0x1081e8u)
                while (offset < memory.toOffset(0x1081e8u) + 4u) {
                    if (offset % 100u == 0u) {
                        println("Scanning offset $offset...")
                    }
                    val symbols = symbolDB.scan(memory, offset)
                    for (symbol in symbols) {
                        println(symbol.toString())
                    }
                    offset += 4u
                }
                break
            }
        }
    }
}

fun main(args: Array<String>) = Cli().subcommands(Scan()).main(args)
