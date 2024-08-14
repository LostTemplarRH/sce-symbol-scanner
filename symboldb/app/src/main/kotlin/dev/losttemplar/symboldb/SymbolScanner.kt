package dev.losttemplar.symboldb

import io.github.oshai.kotlinlogging.KotlinLogging

val logger = KotlinLogging.logger {}

data class ResolvedSymbol(val symbol: Symbol, val actualSize: UInt)
data class UnresolvedSymbol(val symbol: Symbol, val actualSize: UInt)
data class UnknownSymbol(val name: String, val actualSize: UInt)

data class ScanResult(
    val resolved: Map<UInt, ResolvedSymbol>,
    val weaklyResolved: Map<UInt, List<ResolvedSymbol>>,
    val unresolved: Map<UInt, List<UnresolvedSymbol>>,
    val unknownVariants: Map<UInt, UnknownSymbol>
)

class SymbolScanner(private val symbolDB: SymbolDatabase) : SymbolResolver {
    private var addressMap = AddressMap(listOf())
    private var symbolMap = SymbolMap(listOf())
    private val actions = ArrayDeque<ResolutionAction>()
    private val unknownVariants = mutableMapOf<UInt, UnknownSymbol>()
    private val resolutionStatus = mutableMapOf<UInt, ResolutionStatus>()

    fun scan(memory: ProgramMemory, libraryVersions: Map<String, Version>): ScanResult {
        if (logger.isDebugEnabled()) {
            for ((library, version) in libraryVersions) {
                logger.debug { "$library: $version" }
            }
        }

        scanCandidates(memory, libraryVersions)
        while (actions.isNotEmpty()) {
            val doNow = actions.toList()
            actions.clear()
            for (action in doNow) {
                action.execute(addressMap, this)
            }
        }
        return buildResult()
    }

    private fun buildResult(): ScanResult {
        val resolved = mutableMapOf<UInt, ResolvedSymbol>()
        val weaklyResolved = mutableMapOf<UInt, List<ResolvedSymbol>>()
        val unresolved = mutableMapOf<UInt, List<UnresolvedSymbol>>()
        for (address in addressMap.entryAddresses()) {
            val status = resolutionStatus[address] ?: ResolutionStatus.DISCARDED
            val info = addressMap.getAddressInfo(address) ?: continue
            if (status == ResolutionStatus.RESOLVED) {
                resolved[address] = ResolvedSymbol(info.symbols.first().symbol, info.symbols.first().actualSize)
            } else if (status == ResolutionStatus.UNRESOLVED) {
                unresolved[address] = info.symbols.map { UnresolvedSymbol(it.symbol, it.actualSize) }
            } else if (status == ResolutionStatus.WEAKLY_RESOLVED) {
                weaklyResolved[address] = info.symbols.map { ResolvedSymbol(it.symbol, it.actualSize) }
            }
        }
        return ScanResult(resolved, weaklyResolved, unresolved, unknownVariants)
    }

    override fun addAction(action: ResolutionAction) {
        actions.add(action)
    }

    override fun discard(address: UInt) {
        logger.debug { " ...discarded %06X.".format(address.toLong()) }
        resolutionStatus[address] = ResolutionStatus.DISCARDED
    }

    override fun resolveWeakly(instances: Collection<SymbolInstance>) {
        logger.debug { " ...resolving weakly.".format(instances.first().address.toLong()) }
        val representative = instances.first()
        addressMap.retainAll(instances)
        val toRemove = mutableListOf<SymbolInstance>()
        addressMap.resolve(representative.address) {
            discard(it.address)
            toRemove.addAll(it.symbols)
        }
        toRemove.forEach { remove(it, StatusReason.AddressDiscarded) }
        instances.forEach { symbolMap.weaklyResolve(it) }
        if (instances.all { it.symbol.library == instances.first().symbol.library }) {
            actions.add(CheckAdjacentAction(representative))
        }
        instances.forEach { resolutionStatus[it.address] = ResolutionStatus.WEAKLY_RESOLVED }
    }

    override fun resolve(instance: SymbolInstance, reason: StatusReason) {
        if (isResolved(instance)) {
            logger.debug { " ...already resolved.".format(instance.address.toLong()) }
            return
        }

        symbolMap.resolve(instance, reason)
        addressMap.retain(instance)
        val toRemove = mutableListOf<SymbolInstance>()
        addressMap.resolve(instance.address) {
            discard(it.address)
            toRemove.addAll(it.symbols)
        }
        toRemove.forEach { remove(it, StatusReason.AddressDiscarded) }
        removeVariants(instance)
        removeDependentConflicts(instance)
        actions.add(CheckDependenciesAction(instance))
        actions.add(CheckAdjacentAction(instance))
        resolutionStatus[instance.address] = ResolutionStatus.RESOLVED
        logger.debug { " ...resolved $instance." }
    }

    override fun isResolvable(instance: SymbolInstance): Boolean = instance.symbol.staticSize() >= 8u * 16u
    override fun areWeaklyResolvable(instances: Iterable<SymbolInstance>): Boolean {
        return isResolvable(instances.first()) && instances.all { it.actualSize == instances.first().actualSize && it.dependencies == instances.first().dependencies }
    }

    private fun isResolved(instance: SymbolInstance): Boolean {
        return resolutionStatus[instance.address] == ResolutionStatus.RESOLVED
    }

    override fun resolveUnknown(name: String, start: UInt, end: UInt) {
        unknownVariants[start] = UnknownSymbol(name, 8u)
    }

    override fun resolutionStatus(address: UInt): ResolutionStatus =
        resolutionStatus[address] ?: ResolutionStatus.DISCARDED

    private fun removeVariants(instance: SymbolInstance) {
        // Global means only one symbol with this name should appear in the entire executable.
        if (instance.symbol.scope == SymbolScope.GLOBAL) {
            val variants = symbolMap.getVariants(instance)
            logger.trace { " ...remove variants (%s)".format(variants.joinToString(", ") { it.toString() }) }
            for (variant in variants) {
                remove(variant, StatusReason.OtherVariantResolved)
            }
        }
    }

    private fun removeDependentConflicts(instance: SymbolInstance) {
        logger.debug { " ...checking reverse dependents of $instance" }

        val dependents = symbolMap.getDependents(instance).groupBy { it.address }.toMap()
        for ((address, symbols) in dependents) {
            logger.trace {
                "   - %07X: %s".format(
                    address.toLong(),
                    symbols.joinToString(", ") { it.symbol.toString() })
            }
            val toRemove = addressMap.getAddressInfo(address)!!.symbols.filter { !symbols.contains(it) }
            toRemove.forEach { remove(it, StatusReason.InconsistentPairing) }
        }
    }

    override fun remove(instance: SymbolInstance, reason: StatusReason) {
        logger.debug { " ...removed %s because of %s".format(instance.toString(), reason.toString()) }
        if (addressMap.remove(instance)) {
            actions.add(CheckAddressAction(instance.address))
        }
        symbolMap.discard(instance, reason)
    }

    /**
     * Scan over the given [ProgramMemory] for [Symbol]s whose hash matches at an address.
     */
    private fun scanCandidates(memory: ProgramMemory, libraryVersions: Map<String, Version>) {
        val instances = mutableListOf<SymbolInstance>()
        for (offset in 0u..<memory.size() step 4) {
            val address = memory.toAddress(offset)
            val symbols = symbolDB.scan(memory, offset).map { makeSymbolInstance(memory, address, it) }
                .filter {
                    val isViable = it.isViable(memory, libraryVersions)
                    if (!isViable) {
                        logger.trace { "Discarding $it; not viable" }
                    }
                    isViable
                }
            // remove prefixes (variants of a function with the same where one is exactly the beginning of the other)
            // TODO: this information is actually also given by the scanning tree...
            val prefixesRemoved =
                symbols.groupBy { Triple(it.name, it.library, it.dependencies) }
                    .map { entry -> entry.value.maxByOrNull { it.size }!! }
            instances.addAll(prefixesRemoved)
        }

        logger.debug { "Found %d symbol instances".format(instances.count()) }
        symbolMap = SymbolMap(instances)
        val filteredInstances = filterIncompleteDependencies(instances)
        addressMap = AddressMap(filteredInstances)
        val addresses = addressMap.addresses().toMutableSet()
        actions.addAll(addresses.map { CheckAddressAction(it) })
        resolutionStatus.putAll(addresses.map { Pair(it, ResolutionStatus.UNRESOLVED) })
    }

    private fun filterIncompleteDependencies(instances: Collection<SymbolInstance>): List<SymbolInstance> {
        val filter = DependencyFilter(symbolMap)
        logger.debug { "Filtering symbol instances with incomplete dependencies..." }
        filter.filter(instances)
        for (instance in filter.incomplete) {
            logger.debug { " ...discarding %s because of missing dependencies".format(instance.toString()) }
            symbolMap.discard(instance, StatusReason.MissingDependence)
        }
        for (instance in filter.removed) {
            logger.debug { " ...discarding %s because of inconsistent pairing".format(instance.toString()) }
            symbolMap.discard(instance, StatusReason.InconsistentPairing)
        }
        return symbolMap.getByStatus(ResolutionStatus.UNRESOLVED).toList()
    }

    private fun makeSymbolInstance(memory: ProgramMemory, address: UInt, symbol: Symbol): SymbolInstance {
        val startOffset = memory.toOffset(address)
        val dependencies = symbol.resolveDependencies(memory, startOffset)
        var offset = startOffset + symbol.size
        while (memory.readWord(offset) == 0u) offset += 4u
        return SymbolInstance(address, symbol, dependencies, offset - startOffset)
    }
}