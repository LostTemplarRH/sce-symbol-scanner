package ps2_sdk_analysis

import ghidra.app.services.AbstractAnalyzer
import ghidra.app.services.AnalyzerType
import ghidra.app.util.importer.MessageLog
import ghidra.program.model.address.AddressSetView
import ghidra.program.model.listing.Program
import ghidra.util.task.TaskMonitor
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.Logger

import dev.losttemplar.symboldb.SymbolScanner

class SdkFunctionIdentificationAnalyzer : AbstractAnalyzer(
    "Sony PS2 SDK Analyzer", "Identifies and annotates functions from the Sony PS2 SDK", AnalyzerType.BYTE_ANALYZER
) {
    companion object {
        val logger: Logger = LogManager.getLogger(SdkFunctionIdentificationAnalyzer::class.java)
    }

    init {
        logger.info("SdkFunctionIdentifier!")
        setSupportsOneTimeAnalysis(true)
        setDefaultEnablement(true)
    }

    override fun canAnalyze(program: Program?): Boolean {
        return true
    }

    override fun added(program: Program?, set: AddressSetView?, monitor: TaskMonitor?, log: MessageLog?): Boolean {
        monitor!!.isIndeterminate = true

        monitor.isIndeterminate = false
        return true
    }
}
