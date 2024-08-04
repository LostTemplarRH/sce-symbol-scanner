package dev.losttemplar.symboldb

class SymbolMap(instances: Iterable<SymbolInstance>) {
    private val byName = mutableMapOf<String, MutableSet<SymbolInstance>>()
    private val reverseDependences = mutableMapOf<SymbolInstance, MutableSet<SymbolInstance>>()

    init {
        for (instance in instances) {
            byName.getOrPut(instance.symbol.name) { mutableSetOf() }.add(instance)
        }
        for (instance in instances) {
            for ((name, address) in instance.dependencies) {
                val dependence = byName[name] ?: continue
                for (d in dependence) {
                    if (d.address == address) {
                        reverseDependences.getOrPut(d) { mutableSetOf() }.add(instance)
                    }
                }
            }
        }
    }

    fun getVariants(instance: SymbolInstance): List<SymbolInstance> =
        byName[instance.symbol.name]?.filter { it != instance }?.toList() ?: listOf()

    fun getDependents(instance: SymbolInstance): Set<SymbolInstance> = reverseDependences[instance] ?: setOf()
}