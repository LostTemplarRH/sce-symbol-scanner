package dev.losttemplar.symboldb

enum class StatusReason {
    None,
    ConfidentMatch,
    MissingDependence,
    CallerResolved,
    AdjacentLibrary,
    InconsistentPairing,
    OtherVariantResolved,
    AddressDiscarded,
}

data class SymbolStatus(val status: ResolutionStatus, val reason: StatusReason)

class SymbolMap(instances: Iterable<SymbolInstance>) {
    private val byName = mutableMapOf<String, MutableSet<SymbolInstance>>()
    private val byLibrary = mutableMapOf<String, MutableSet<SymbolInstance>>()
    private val reverseDependences = mutableMapOf<SymbolInstance, MutableSet<SymbolInstance>>()
    private val symbolStatus = mutableMapOf<SymbolInstance, SymbolStatus>()
    private val byStatus =
        mutableMapOf<ResolutionStatus, MutableSet<SymbolInstance>>(
            ResolutionStatus.UNRESOLVED to mutableSetOf(),
            ResolutionStatus.RESOLVED to mutableSetOf(),
            ResolutionStatus.DISCARDED to mutableSetOf(),
            ResolutionStatus.WEAKLY_RESOLVED to mutableSetOf(),
        )

    init {
        for (instance in instances) {
            byName.getOrPut(instance.symbol.name) { mutableSetOf() }.add(instance)
            byLibrary.getOrPut(instance.symbol.library) { mutableSetOf() }.add(instance)
            symbolStatus[instance] = SymbolStatus(ResolutionStatus.UNRESOLVED, StatusReason.None)
            byStatus[ResolutionStatus.UNRESOLVED]!!.add(instance)
        }
        for (instance in instances) {
            for ((name, dependency) in instance.dependencies) {
                val candidates = byName[name] ?: continue
                for (c in candidates) {
                    if (dependency.isLocal && c.symbol.library != instance.symbol.library) continue
                    if (c.address == dependency.address) {
                        reverseDependences.getOrPut(c) { mutableSetOf() }.add(instance)
                    }
                }
            }
        }
    }

    fun discard(instance: SymbolInstance, reason: StatusReason) {
        changeStatus(instance, reason, ResolutionStatus.DISCARDED)
    }

    fun resolve(instance: SymbolInstance, reason: StatusReason) {
        changeStatus(instance, reason, ResolutionStatus.RESOLVED)
    }

    fun weaklyResolve(instance: SymbolInstance) {
        changeStatus(instance, StatusReason.None, ResolutionStatus.WEAKLY_RESOLVED)
    }

    private fun changeStatus(instance: SymbolInstance, reason: StatusReason, status: ResolutionStatus) {
        val oldStatus = symbolStatus[instance]!!
        symbolStatus[instance] = SymbolStatus(status, reason)
        byStatus[oldStatus.status]!!.remove(instance)
        byStatus[status]!!.add(instance)
    }

    fun getInstances(name: String, address: UInt): List<SymbolInstance> =
        byName[name]?.filter { it.address == address }?.toList() ?: listOf()

    fun getLibraries(): List<String> = byLibrary.keys.toList()
    fun getByLibrary(library: String): Set<SymbolInstance> = byLibrary[library] ?: setOf()

    fun getInstances(library: String, name: String, address: UInt): List<SymbolInstance> =
        byName[name]?.filter { it.symbol.library == library && it.address == address }?.toList() ?: listOf()

    fun getVariants(instance: SymbolInstance): List<SymbolInstance> =
        byName[instance.symbol.name]?.filter { it != instance }?.toList() ?: listOf()

    fun getDependents(instance: SymbolInstance): Set<SymbolInstance> =
        reverseDependences[instance]?.filter { symbolStatus[it]!!.status != ResolutionStatus.DISCARDED }?.toSet()
            ?: setOf()

    fun getByStatus(status: ResolutionStatus): Set<SymbolInstance> = byStatus[status]!!
}