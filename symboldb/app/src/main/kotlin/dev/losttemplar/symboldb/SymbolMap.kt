package dev.losttemplar.symboldb

enum class StatusReason {
    None,
    ConfidentMatch,
    MissingDependence,
    CallerResolved,
    AdjacentLibrary,
    InconsistentPairing,
}

data class SymbolStatus(val status: ResolutionStatus, val reason: StatusReason)

class SymbolMap(instances: Iterable<SymbolInstance>) {
    private val byName = mutableMapOf<String, MutableSet<SymbolInstance>>()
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
            symbolStatus[instance] = SymbolStatus(ResolutionStatus.UNRESOLVED, StatusReason.None)
            byStatus[ResolutionStatus.UNRESOLVED]!!.add(instance)
        }
        /*
        for (instance in instances) {
            for ((name, address) in instance.dependencies) {
                val dependence = byName[name] ?: continue
                for (d in dependence) {
                    if (d.address == address) {
                        reverseDependences.getOrPut(d) { mutableSetOf() }.add(instance)
                    }
                }
            }
        }*/
    }

    fun discard(instance: SymbolInstance, reason: StatusReason) {
        changeStatus(instance, reason, ResolutionStatus.DISCARDED)
    }

    fun resolve(instance: SymbolInstance, reason: StatusReason) {
        changeStatus(instance, reason, ResolutionStatus.RESOLVED)
    }

    fun weaklyResolve(instance: SymbolInstance, reason: StatusReason) {
        changeStatus(instance, reason, ResolutionStatus.WEAKLY_RESOLVED)
    }

    private fun changeStatus(instance: SymbolInstance, reason: StatusReason, status: ResolutionStatus) {
        val oldStatus = symbolStatus[instance]!!
        symbolStatus[instance] = SymbolStatus(status, reason)
        byStatus[oldStatus.status]!!.remove(instance)
        byStatus[status]!!.add(instance)
    }

    fun getInstances(name: String, address: UInt): List<SymbolInstance> =
        byName[name]?.filter { it.address == address }?.toList() ?: listOf()

    fun getInstances(library: String, name: String, address: UInt): List<SymbolInstance> =
        byName[name]?.filter { it.symbol.library == library && it.address == address }?.toList() ?: listOf()

    fun getVariants(instance: SymbolInstance): List<SymbolInstance> =
        byName[instance.symbol.name]?.filter { it != instance }?.toList() ?: listOf()

    fun getDependents(instance: SymbolInstance): Set<SymbolInstance> = reverseDependences[instance] ?: setOf()

    fun getByStatus(status: ResolutionStatus): Set<SymbolInstance> = byStatus[status]!!
}