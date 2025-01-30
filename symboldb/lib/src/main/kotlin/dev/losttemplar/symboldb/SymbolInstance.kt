package dev.losttemplar.symboldb

data class SymbolDependency(val address: UInt, val isLocal: Boolean, val isExternal: Boolean)

enum class ResolutionStatus {
    UNRESOLVED,
    RESOLVED,
    DISCARDED,
}

enum class ResolutionStatusReason {
    None,
    Initial,
    ConfidentMatch,
    MissingDependence,
    CallerResolved,
    AdjacentLibrary,
    InconsistentPairing,
    OtherVariantResolved,
    AddressDiscarded,
}

data class SymbolStatus(val status: ResolutionStatus, val reason: ResolutionStatusReason)

data class SymbolInstanceEquivalence(val instance: SymbolInstance) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as SymbolInstanceEquivalence

        if (instance.address != other.instance.address) return false
        //if (!instance.hash.contentEquals(other.instance.hash)) return false
        //if (instance.dependencies != other.instance.dependencies) return false
        if (instance.library != other.instance.library) return false
        if (instance.size != other.instance.size) return false

        return true
    }

    override fun hashCode(): Int {
        var result = instance.address.hashCode()
        //result = 31 * result + instance.hash.contentHashCode()
        //result = 31 * result + instance.dependencies.hashCode()
        result = 31 * result + instance.library.hashCode()
        result = 31 * result + instance.size.hashCode()
        return result
    }
}

enum class SymbolViability {
    Viable,
    NotExecutable,
    WrongLibraryVersion,
}

class SymbolInstance(
    val address: UInt,
    val symbol: Symbol,
    val dependencies: Map<String, SymbolDependency>,
    val actualSize: UInt = symbol.size,
) {
    val start: UInt get() = address
    val end: UInt get() = address + actualSize
    val size: UInt get() = symbol.size
    val library: String get() = symbol.library
    val variantHash: UInt get() = symbol.variantHash
    val hash: ByteArray get() = symbol.hash

    var isRepresentative = false
    var status = SymbolStatus(ResolutionStatus.UNRESOLVED, ResolutionStatusReason.Initial)
    val isResolved: Boolean get() = status.status == ResolutionStatus.RESOLVED
    val isNotDiscarded: Boolean get() = status.status != ResolutionStatus.DISCARDED

    fun equivalence(): SymbolInstanceEquivalence = SymbolInstanceEquivalence(this)
    fun shouldBeUnique(): Boolean {
        return symbol.scope == SymbolScope.GLOBAL && !isRepresentative
    }

    fun isViable(memory: ProgramMemory, libraryVersions: Map<String, Version>): SymbolViability {
        for ((_, dependency) in dependencies) {
            if (memory.isNotExecutable(dependency.address)) {
                return SymbolViability.NotExecutable
            }
        }
        val libraryVersion = libraryVersions[symbol.library] ?: return SymbolViability.Viable
        return if (symbol.libraryVersions.any { libraryVersion.matchesUpToMinor(it) }) {
            SymbolViability.Viable
        } else {
            SymbolViability.WrongLibraryVersion
        }
    }

    override fun toString(): String =
        "%s[%07x:%07x]".format(
            symbol.uniqueName(),
            start.toLong(),
            end.toLong(),
        )
}
