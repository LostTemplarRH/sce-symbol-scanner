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
        addressMap.resolve(representative.address) { discard(it.address) }
        actions.add(CheckDependenciesAction(representative))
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
        addressMap.resolve(instance.address) { discard(it.address) }
        //removeDependentConflicts(instance)
        actions.add(CheckDependenciesAction(instance))
        actions.add(CheckAdjacentAction(instance))
        resolutionStatus[instance.address] = ResolutionStatus.RESOLVED
        logger.debug {
            " ...resolved %06X-%06X -> %s.".format(
                instance.address.toLong(),
                instance.end.toLong(),
                instance.symbol.name
            )
        }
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
        //addressMap.clear(start, end)
    }

    override fun resolutionStatus(address: UInt): ResolutionStatus =
        resolutionStatus[address] ?: ResolutionStatus.DISCARDED

    /*
    private fun removeVariants(instance: SymbolInstance) {
        // Global means only one symbol with this name should appear in the entire executable.
        if (instance.symbol.scope == SymbolScope.GLOBAL) {
            val variants = symbolMap.getVariants(instance)
            println(" ...remove variants (%s)".format(variants.joinToString(", ") { it.symbol.library }))
            for (variant in variants) {
                remove(variant)
                for (dependent in symbolMap.getDependents(variant)) {
                    remove(dependent)
                }
            }
        }
    }

    private fun removeDependentConflicts(instance: SymbolInstance) {
        println(
            " ...checking reverse dependents of %s @ %06X".format(
                instance.symbol.name,
                instance.address.toLong()
            )
        )
        val dependents = symbolMap.getDependents(instance).groupBy { it.address }.toMap()
        for ((address, symbols) in dependents) {
            println("   - %s @ %06X".format(symbols.joinToString(", ") { it.symbol.name }, address.toLong()))
            if (symbols.count() > 1) continue
            val dependent = symbols.first()
            if (isUnresolved(resolutionStatus(dependent.address))) {
                actions.add(ResolveAction(dependent))
            }
        }
    }
    */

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
                .filter { it.isViable(memory, libraryVersions) }
            instances.addAll(symbols)
        }
        logger.debug { "Found %d symbol instances".format(instances.count()) }
        symbolMap = SymbolMap(instances)
        val filteredInstances = filterIncompleteDependencies(instances)
        addressMap = AddressMap(filteredInstances)
        val addresses = addressMap.addresses().toMutableSet()
        actions.addAll(addresses.map { CheckAddressAction(it) })
        resolutionStatus.putAll(addresses.map { Pair(it, ResolutionStatus.UNRESOLVED) })
    }

    private class IncompleteDependencyFilter(val symbolMap: SymbolMap) {
        val incomplete = mutableSetOf<SymbolInstance>()
        val complete = mutableSetOf<SymbolInstance>()
        val removed = mutableSetOf<SymbolInstance>()
        private val inflight = mutableSetOf<SymbolInstance>()

        fun filter(instances: Collection<SymbolInstance>) {
            for (instance in instances) {
                if (removed.contains(instance) || incomplete.contains(instance) || complete.contains(instance) || instance.dependencies.isEmpty()) continue
                inflight.clear()
                filter(instance, 0)
            }
        }

        private fun filter(instance: SymbolInstance, depth: Int): Boolean {
            if (inflight.contains(instance)) {
                logger.trace { "%s└─recursion detected: %s ✔".format("│ ".repeat(depth), instance) }
                // Assume completeness because
                //  a) the dependency exists (it's recursion after all)
                //  b) if the call chain is incomplete somewhere, it will still get found out
                return false
            }
            inflight.add(instance)
            logger.trace { "%schecking %s".format("│ ".repeat(depth), instance) }
            var isIncomplete = false
            for ((name, dependency) in instance.dependencies) {
                val instances = symbolMap.getInstances(name, dependency.address)
                if (dependency.isLocal) {
                    for (i in instances) {
                        if (i.symbol.library != instance.symbol.library) {
                            removed.add(i)
                        }
                    }
                }
                val candidates = eliminateIdenticals(instances)
                if (candidates.isEmpty()) {
                    logger.trace {
                        "%s│ dependency %s@%07X not found ✘".format(
                            "│ ".repeat(depth),
                            name,
                            dependency.address.toLong()
                        )
                    }
                    isIncomplete = true
                }

                val matches = mutableListOf<SymbolInstance>()
                for (candidate in candidates) {
                    if (!filter(candidate, depth + 1)) {
                        matches.add(candidate)
                    }
                }
                if (matches.isEmpty()) {
                    isIncomplete = true
                } else if (matches.count() > 1) {
                    for (match in matches) {
                        logger.trace { "More than one dependency matches:" }
                        logger.trace {
                            "  - %s ; %s".format(
                                match,
                                match.dependencies.entries.toList()
                                    .joinToString { "%s:%07X\n".format(it.key, it.value.address.toLong()) })
                        }
                    }
                    //throw AssertionError("more than one dependency matches; should not happen")
                }
            }
            if (isIncomplete) {
                logger.trace { "%s└─▶ %s ✘".format("│ ".repeat(depth), instance) }
                incomplete.add(instance)
            } else {
                logger.trace { "%s└─▶ %s ✔".format("│ ".repeat(depth), instance) }
                complete.add(instance)
            }
            inflight.remove(instance)
            return isIncomplete
        }

        private data class SymbolUniqueness(
            val name: String,
            val hash: String,
            val dependencies: Map<String, SymbolDependency>,
            val size: UInt
        )

        private fun eliminateIdenticals(candidates: Collection<SymbolInstance>): List<SymbolInstance> {
            return candidates.distinctBy {
                SymbolUniqueness(
                    it.symbol.name,
                    it.symbol.hash.toHexString(),
                    it.dependencies,
                    it.symbol.size
                )
            }
        }
    }

    private fun filterIncompleteDependencies(instances: Collection<SymbolInstance>): List<SymbolInstance> {
        val filter = IncompleteDependencyFilter(symbolMap)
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