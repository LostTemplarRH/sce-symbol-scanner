package ps2_sdk_analysis

import dev.losttemplar.symboldb.*
import ghidra.app.cmd.function.ApplyFunctionSignatureCmd
import ghidra.app.plugin.core.analysis.AutoAnalysisManager
import ghidra.app.services.AbstractAnalyzer
import ghidra.app.services.AnalysisPriority
import ghidra.app.services.AnalyzerType
import ghidra.app.util.importer.MessageLog
import ghidra.framework.Application
import ghidra.program.model.address.Address
import ghidra.program.model.address.AddressSet
import ghidra.program.model.address.AddressSetView
import ghidra.program.model.data.CategoryPath
import ghidra.program.model.data.DataTypeManager
import ghidra.program.model.data.FileDataTypeManager
import ghidra.program.model.data.FunctionDefinition
import ghidra.program.model.data.FunctionDefinitionDataType
import ghidra.program.model.listing.Program
import ghidra.program.model.mem.Memory
import ghidra.program.model.mem.MemoryBlock
import ghidra.program.model.symbol.SourceType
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

    var sdkDataTypeManager: DataTypeManager? = null

    init {
        setSupportsOneTimeAnalysis(true)
        setDefaultEnablement(true)
        priority = AnalysisPriority.FUNCTION_ID_ANALYSIS.before()
    }

    override fun canAnalyze(program: Program?): Boolean {
        return true
    }

    private data class GhidraScanResult(
        val resolved: Map<Address, List<ResolvedSymbol>>,
        val unresolved: Map<Address, List<UnresolvedSymbol>>,
        val unknownVariants: Map<Address, UnknownSymbol>,
    )

    private fun scan(program: Program, set: AddressSetView, monitor: TaskMonitor): GhidraScanResult {
        val symbolsJson =
            Application.getModuleDataFile("ghidra-scesdk-detection", "symboldb/symbols.json").getFile(true)
        val treeJson = Application.getModuleDataFile("ghidra-scesdk-detection", "symboldb/tree.json").getFile(true)

        val symbolDB = SymbolDatabase(symbolsJson, treeJson)
        val scanner = SymbolScanner(symbolDB)
        val memory = program.memory
        val blocks = memory.blocks

        // Detect library versions from strings
        var libraryVersions: Map<String, Version> = mapOf()
        for (block in blocks) {
            val data = ByteArray(block.size.toInt())
            block.getBytes(block.start, data)
            libraryVersions = LibraryVersionScanner().scan(data)
            if (libraryVersions.isNotEmpty()) {
                break
            }
        }

        // Scan for symbols in executable memory blocks
        for (block in blocks) {
            val executable = (block.flags and MemoryBlock.EXECUTE) != 0
            logger.info(
                "Memory block '{}': {} - {} ({})", block.name, block.start, block.end, if (executable) "E" else "-"
            )
            if (executable) {
                val programMemory =
                    GhidraProgramMemory(memory, block.start, block.end.subtract(block.start).toUInt() + 1u)
                val scanResult = scanner.scan(programMemory, libraryVersions)
                val addressSpace = block.start.addressSpace
                return GhidraScanResult(
                    scanResult.resolved.mapKeys { addressSpace.getAddress(it.key.toLong()) },
                    scanResult.unresolved.mapKeys { addressSpace.getAddress(it.key.toLong()) },
                    scanResult.unknownVariants.mapKeys { addressSpace.getAddress(it.key.toLong()) },
                )
            }
        }

        return GhidraScanResult(mapOf(), mapOf(), mapOf())
    }

    private fun resolve(program: Program, addresses: Map<Address, List<ResolvedSymbol>>, monitor: TaskMonitor) {
        for ((address, symbols) in addresses) {
            if (symbols.size == 1) {
                resolveUnambiguous(program, address, symbols.first(), monitor)
            } else {
                resolveAmbiguous(program, address, symbols)
            }
        }
    }

    private fun resolveAmbiguous(program: Program, address: Address, symbols: List<ResolvedSymbol>) {
        // combine names? select one name and write others in comments?
        logger.info("Not creating function at {} because of ambiguity", address)
    }

    private fun resolveUnambiguous(program: Program, address: Address, symbol: ResolvedSymbol, monitor: TaskMonitor) {
        val listing = program.listing
        val end = address.add(symbol.actualSize.toLong() - 1)
        if (listing.isUndefined(address, end)) {
            logger.debug("Creating new function at {}", address)
            val body = AddressSet(address, address.add(symbol.actualSize.toLong() - 1))
            listing.createFunction(symbol.symbol.name, address, body, SourceType.ANALYSIS)
            applySignature(program, address, symbol.symbol, monitor)
        } else {
            val function = listing.getFunctionAt(address)
            if (function != null && function.body.numAddressRanges == 1) {
                val size = function.body.maxAddress.subtract(function.body.minAddress).toUInt() + 1u
                if (size == symbol.actualSize || size == symbol.symbol.size) {
                    logger.debug("Renaming and retyping existing function {} at {}", function.name, address)
                    function.setName(symbol.symbol.name, SourceType.ANALYSIS)
                    applySignature(program, address, symbol.symbol, monitor)
                } else {
                    logger.info(
                        "Existing function at {} with size {} does not match size expected size {} or {}",
                        address,
                        size,
                        symbol.actualSize,
                        symbol.symbol.size
                    )
                }
            } else {
                // not a function or not a single address range
                if (function == null) {
                    logger.info(
                        "Cannot create function {} at {} because of non-function data",
                        symbol.symbol.name,
                        address
                    )
                } else {
                    logger.info("Function at {} has {} address ranges", address, function.body.numAddressRanges)
                }
            }
        }
    }

    private fun applySignature(
        program: Program,
        address: Address,
        symbol: Symbol,
        monitor: TaskMonitor
    ) {
        val category = CategoryPath("/sdk/${symbol.library}/functions")
        val definition = sdkDataTypeManager!!.getDataType(category, symbol.name)
        if (definition == null) {
            logger.debug("No function definition found for {}.{}", symbol.library, symbol.name)
            return
        }
        val command = ApplyFunctionSignatureCmd(address, definition as FunctionDefinition, SourceType.ANALYSIS)
        command.applyTo(program, monitor)
    }

    private fun openSdkDataTypeManager(program: Program) {
        val dtmService = AutoAnalysisManager.getAnalysisManager(program).dataTypeManagerService
        for (dtm in dtmService.dataTypeManagers) {
            if (dtm.name === "ps2sdk") {
                logger.info("Closing already opened pspsdk data type manager")
                sdkDataTypeManager = dtm
                return
            }
        }

        // If not already open, open the GDT file.
        val sdkArchive = Application.getModuleDataFile("ghidra-scesdk-detection", "ps2sdk.gdt")
        sdkDataTypeManager = dtmService.openArchive(sdkArchive, false)
    }

    override fun added(program: Program?, set: AddressSetView?, monitor: TaskMonitor?, log: MessageLog?): Boolean {
        monitor!!.isIndeterminate = true
        val scanResult = scan(program!!, set!!, monitor)

        if (scanResult.resolved.isNotEmpty()) {
            if (sdkDataTypeManager == null) {
                openSdkDataTypeManager(program)
            }
            resolve(program, scanResult.resolved, monitor)
        }

        monitor.isIndeterminate = false
        return true
    }
}
