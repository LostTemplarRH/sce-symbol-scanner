package ps2_sdk_analysis

import dev.losttemplar.symboldb.LibraryVersionScanner
import dev.losttemplar.symboldb.ProgramMemory
import dev.losttemplar.symboldb.SymbolDatabase
import dev.losttemplar.symboldb.SymbolScanner
import dev.losttemplar.symboldb.ScanResult
import ghidra.app.services.AbstractAnalyzer
import ghidra.app.services.AnalysisPriority
import ghidra.app.services.AnalyzerType
import ghidra.app.util.importer.MessageLog
import ghidra.framework.Application
import ghidra.program.model.address.Address
import ghidra.program.model.address.AddressSetView
import ghidra.program.model.listing.Program
import ghidra.program.model.mem.Memory
import ghidra.program.model.mem.MemoryBlock
import ghidra.util.task.TaskMonitor
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.Logger


class GhidraProgramMemory(val memory: Memory, val start: Address, val size: UInt) : ProgramMemory {

    init {
        val end = start.add(size.toLong() - 1)
        if (!memory.contains(start, end)) {
            throw IllegalArgumentException("address range not part of memory")
        }
    }

    private fun convert(address: Address): UInt = address.offset.toUInt()
    private fun convert(offset: UInt): Address = start.add(offset.toLong())

    override fun readWord(offset: UInt): UInt {
        return memory.getInt(convert(offset)).toUInt()
    }

    override fun extract(offset: UInt, size: UInt): ByteArray {
        val bytes = ByteArray(size.toInt())
        memory.getBytes(convert(offset), bytes)
        return bytes
    }

    override fun size(): UInt = size

    override fun toOffset(address: UInt): UInt =
        memory.minAddress.addressSpace.getAddress(address.toLong()).subtract(start).toUInt()

    override fun toAddress(offset: UInt): UInt = start.add(offset.toLong()).offset.toUInt()

    override fun isNotExecutable(address: UInt): Boolean {
        val block = memory.getBlock(convert(toAddress(address))) ?: return true
        return (block.flags and MemoryBlock.EXECUTE) == 0
    }

    override fun getStart(): UInt = start.offset.toUInt()

    override fun getEnd(): UInt = start.add(size.toLong()).offset.toUInt()

}

class SdkFunctionIdentificationAnalyzer : AbstractAnalyzer(
    "Sony PS2 SDK Analyzer", "Identifies and annotates functions from the Sony PS2 SDK", AnalyzerType.BYTE_ANALYZER
) {
    companion object {
        val logger: Logger = LogManager.getLogger(SdkFunctionIdentificationAnalyzer::class.java)
    }

    init {
        setSupportsOneTimeAnalysis(true)
        setDefaultEnablement(true)
        priority = AnalysisPriority.FUNCTION_ID_ANALYSIS
    }

    override fun canAnalyze(program: Program?): Boolean {
        return true
    }

    override fun added(program: Program?, set: AddressSetView?, monitor: TaskMonitor?, log: MessageLog?): Boolean {
        monitor!!.isIndeterminate = true

        val symbolsJson =
            Application.getModuleDataFile("ghidra-scesdk-detection", "symboldb/symbols.json").getFile(true)
        val treeJson = Application.getModuleDataFile("ghidra-scesdk-detection", "symboldb/tree.json").getFile(true)

        val symbolDB = SymbolDatabase(symbolsJson, treeJson)
        val scanner = SymbolScanner(symbolDB)
        val memory = program!!.memory
        val blocks = memory.blocks
        var scanResult: ScanResult? = null
        for (block in blocks) {
            val executable = (block.flags and MemoryBlock.EXECUTE) != 0
            logger.info(
                "Memory block '{}': {} - {} ({})", block.name, block.start, block.end, if (executable) "E" else "-"
            )
            if (executable) {
                val programMemory =
                    GhidraProgramMemory(memory, block.start, block.end.subtract(block.start).toUInt() + 1u)
                val data = ByteArray(block.size.toInt())
                block.getBytes(block.start, data)
                val libraryVersions = LibraryVersionScanner().scan(data)
                scanResult = scanner.scan(programMemory, libraryVersions)
            }
        }

        monitor.isIndeterminate = false
        return true
    }
}
