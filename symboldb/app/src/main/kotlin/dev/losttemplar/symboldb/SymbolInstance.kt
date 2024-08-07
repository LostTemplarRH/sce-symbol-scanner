package dev.losttemplar.symboldb

data class SymbolDependency(val address: UInt, val isLocal: Boolean, val isExternal: Boolean)

class SymbolInstance(
    val address: UInt,
    val symbol: Symbol,
    val dependencies: Map<String, SymbolDependency>,
    val actualSize: UInt = symbol.size
) {
    val start: UInt get() = address
    val end: UInt get() = address + actualSize

    fun isViable(memory: ProgramMemory, libraryVersions: Map<String, Version>): Boolean {
        for ((_, dependency) in dependencies) {
            if (memory.isNotExecutable(dependency.address)) {
                return false
            }
        }
        val libraryVersion = libraryVersions[symbol.library] ?: return true
        return symbol.libraryVersions.any { libraryVersion.matchesUpToMinor(it) }
    }

    override fun toString(): String =
        "%s[%07x:%07x]".format(
            symbol.uniqueName(),
            start.toLong(),
            end.toLong(),
        )
}
