package ps2_sdk_analysis

import dev.losttemplar.symboldb.*
import ghidra.app.cmd.function.ApplyFunctionSignatureCmd
import ghidra.app.plugin.core.analysis.AutoAnalysisManager
import ghidra.app.services.AbstractAnalyzer
import ghidra.app.services.AnalysisPriority
import ghidra.app.services.AnalyzerType
import ghidra.app.util.importer.MessageLog
import ghidra.framework.Application
import ghidra.program.disassemble.Disassembler
import ghidra.program.disassemble.DisassemblerMessageListener
import ghidra.program.model.address.Address
import ghidra.program.model.address.AddressSet
import ghidra.program.model.address.AddressSetView
import ghidra.program.model.data.CategoryPath
import ghidra.program.model.data.DataTypeManager
import ghidra.program.model.data.FunctionDefinition
import ghidra.program.model.listing.Listing
import ghidra.program.model.listing.Program
import ghidra.program.model.mem.MemoryBlock
import ghidra.program.model.symbol.SourceType
import ghidra.util.task.TaskMonitor
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.Logger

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

        val symbolDB = SymbolDatabase(symbolsJson.inputStream(), treeJson.inputStream())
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

    private enum class Classification {
        Unobstructed, InstructionsWithoutFunction, MatchingFunction, MatchingFunctionWithHoles, NonFunctionData, NonMatchingFunction,
    }

    private fun isOnlyCode(listing: Listing, start: Address, end: Address): Boolean {
        var address = start
        while (address <= end) {
            val isUndefined = listing.isUndefined(address, address.add(3))
            val isCode = listing.getCodeUnitAt(address) != null
            if (!isUndefined && !isCode) return false
            address = address.add(4)
        }
        return true
    }

    private fun classifyAddressRange(program: Program, address: Address, symbol: ResolvedSymbol): Classification {
        val listing = program.listing
        val end = address.add(symbol.actualSize.toLong() - 1)
        if (listing.isUndefined(address, end)) {
            return Classification.Unobstructed
        }

        val function = listing.getFunctionAt(address)
        if (function == null) {
            if (listing.getFunctionContaining(address) != null) {
                return Classification.NonMatchingFunction
            }
            val isCode = isOnlyCode(listing, address, end)
            return if (isCode) {
                Classification.InstructionsWithoutFunction
            } else {
                Classification.NonFunctionData
            }
        }

        val functionSize = function.body.maxAddress.subtract(function.body.minAddress).toUInt() + 1u
        if (functionSize == symbol.actualSize || functionSize == symbol.symbol.size) {
            return if (function.body.numAddressRanges == 1) {
                Classification.MatchingFunction
            } else {
                Classification.MatchingFunctionWithHoles
            }
        } else if (functionSize < symbol.actualSize) {
            val remainingSize = symbol.actualSize - functionSize
            val start = function.body.maxAddress.add(1)
            val end = start.add(remainingSize.toLong() - 1)
            if (listing.isUndefined(start, end)) {
                return Classification.MatchingFunctionWithHoles
            }
        }

        return Classification.NonMatchingFunction
    }

    private fun disassembleAddressRange(program: Program, address: Address, body: AddressSet, monitor: TaskMonitor) {
        val disassembler: Disassembler = Disassembler.getDisassembler(
            program, monitor, DisassemblerMessageListener.IGNORE
        )
        disassembler.disassemble(address, body, true)
    }

    private fun resolveUnambiguous(program: Program, address: Address, symbol: ResolvedSymbol, monitor: TaskMonitor) {
        val listing = program.listing

        val classification = classifyAddressRange(program, address, symbol)
        when (classification) {
            Classification.Unobstructed, Classification.InstructionsWithoutFunction -> {
                logger.debug("Creating function {} at {}", symbol.symbol.name, address)
                val body = AddressSet(address, address.add(symbol.actualSize.toLong() - 1))
                disassembleAddressRange(program, address, body, monitor)
                listing.createFunction(symbol.symbol.name, address, body, SourceType.ANALYSIS)
            }

            Classification.MatchingFunction -> {
                logger.debug("Renaming and retyping function {} at {}", symbol.symbol.name, address)
                val function = listing.getFunctionAt(address)
                function.setName(symbol.symbol.name, SourceType.ANALYSIS)
            }

            Classification.MatchingFunctionWithHoles -> {
                logger.debug("Recreating function {} at {}", symbol.symbol.name, address)
                listing.removeFunction(address)
                val body = AddressSet(address, address.add(symbol.actualSize.toLong() - 1))
                disassembleAddressRange(program, address, body, monitor)
                listing.createFunction(symbol.symbol.name, address, body, SourceType.ANALYSIS)
            }

            else -> {
                logger.debug(
                    "Could not create function {}.{} at {} because of {}",
                    symbol.symbol.library,
                    symbol.symbol.name,
                    address,
                    classification
                )
                return
            }
        }


        applySignature(program, address, symbol.symbol, monitor)
    }

    private fun applySignature(
        program: Program, address: Address, symbol: Symbol, monitor: TaskMonitor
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
