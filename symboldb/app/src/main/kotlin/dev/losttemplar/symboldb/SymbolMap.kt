package dev.losttemplar.symboldb


class SymbolMap(instances: Iterable<SymbolInstance>) {
    private val byName = mutableMapOf<String, MutableSet<SymbolInstance>>()
    private val byLibrary = mutableMapOf<String, MutableSet<SymbolInstance>>()
    private val reverseDependences = mutableMapOf<SymbolInstance, MutableSet<SymbolInstance>>()
    private val symbolStatus = mutableMapOf<SymbolInstance, SymbolStatus>()

    init {
        for (instance in instances) {
            byName.getOrPut(instance.symbol.name) { mutableSetOf() }.add(instance)
            byLibrary.getOrPut(instance.symbol.library) { mutableSetOf() }.add(instance)
            symbolStatus[instance] = SymbolStatus(ResolutionStatus.UNRESOLVED, ResolutionStatusReason.None)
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

    fun getInstances(name: String, address: UInt): List<SymbolInstance> =
        byName[name]?.filter { it.address == address }?.toList() ?: listOf()

    fun getLibraries(): List<String> = byLibrary.keys.toList()
    fun getByLibrary(library: String): Set<SymbolInstance> = byLibrary[library] ?: setOf()

    fun getInstances(library: String, name: String, address: UInt): List<SymbolInstance> =
        byName[name]?.filter { it.symbol.library == library && it.address == address }?.toList() ?: listOf()

    fun getVariants(instance: SymbolInstance): List<SymbolInstance> =
        byName[instance.symbol.name]?.filter { it != instance }?.toList() ?: listOf()

    fun getDependents(instance: SymbolInstance): Set<SymbolInstance> =
        reverseDependences[instance]?.filter { it.status.status != ResolutionStatus.DISCARDED }?.toSet()
            ?: setOf()
}