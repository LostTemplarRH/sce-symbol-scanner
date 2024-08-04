package dev.losttemplar.symboldb

data class ResolvedSymbol(val symbol: Symbol, val actualSize: UInt)
data class UnresolvedSymbol(val symbol: Symbol, val actualSize: UInt)
data class UnknownSymbol(val name: String, val actualSize: UInt)

data class ScanResult(
    val resolved: Map<UInt, ResolvedSymbol>,
    val weaklyResolved: Map<UInt, List<ResolvedSymbol>>,
    val unresolved: Map<UInt, List<UnresolvedSymbol>>,
    val unknownVariants: Map<UInt, UnknownSymbol>
)

interface ResolutionAction {
    fun execute(addressMap: AddressMap, resolver: SymbolResolver)
}

interface SymbolResolver {
    fun discard(address: UInt)
    fun resolve(instance: SymbolInstance)
    fun resolveUnknown(name: String, start: UInt, end: UInt)
    fun resolveWeakly(instances: Collection<SymbolInstance>)
    fun resolutionStatus(address: UInt): ResolutionStatus
    fun isResolvable(instance: SymbolInstance): Boolean
    fun areWeaklyResolvable(instances: Iterable<SymbolInstance>): Boolean
}

class CheckAddressAction(private val address: UInt) : ResolutionAction {
    override fun execute(addressMap: AddressMap, resolver: SymbolResolver) {
        println("Checking address %06X".format(address.toLong()))
        val info = addressMap.getAddressInfo(address) ?: return
        println(" ...with symbols %s".format(info.symbols.joinToString(",") { it.symbol.name }))
        if (info.symbols.isEmpty()) {
            resolver.discard(address)
        } else if (info.symbols.count() == 1) {
            val instance = info.symbols.first()
            if (resolver.isResolvable(instance)) {
                resolver.resolve(instance)
            }
        } else {
            if (resolver.areWeaklyResolvable(info.symbols)) {
                resolver.resolveWeakly(info.symbols)
            }
        }
    }
}

class ResolveAction(private val instance: SymbolInstance) : ResolutionAction {
    override fun execute(addressMap: AddressMap, resolver: SymbolResolver) {
        resolver.resolve(instance)
    }
}

class CheckDependenciesAction(private val instance: SymbolInstance) : ResolutionAction {
    override fun execute(addressMap: AddressMap, resolver: SymbolResolver) {
        println("Try resolving dependencies of %s @ %06X".format(instance.symbol.name, instance.address.toLong()))
        for ((name, address) in instance.dependencies) {
            println(
                "  try resolving dependency %s @ %06X".format(
                    name, address.toLong()
                )
            )
            val info = addressMap.getAddressInfo(address)
            val instances = info?.symbols?.filter { it.symbol.name == name } ?: listOf()
            if (instances.isEmpty()) {
                println("    -> unknown variant".format(name, address.toLong()))
                resolver.resolveUnknown(name, address, address + 8u)
            } else {
                val largestInstance = instances.maxBy { it.actualSize }
                println("    -> %s:%d".format(name, largestInstance.actualSize.toLong()))
                resolver.resolve(largestInstance)
            }
        }
    }
}

class CheckAdjacentAction(private val instance: SymbolInstance) : ResolutionAction {
    override fun execute(addressMap: AddressMap, resolver: SymbolResolver) {
        checkSuccessor(instance, addressMap, resolver)
        checkPredecessor(instance, addressMap, resolver)
    }

    private fun checkSuccessor(instance: SymbolInstance, addressMap: AddressMap, resolver: SymbolResolver) {
        if (isAtLeastWeaklyResolved(resolver.resolutionStatus(instance.address + instance.actualSize))) return
        println("  try resolving successor @ %06X".format(instance.end.toLong()))
        val successors = addressMap.getSuccessors(instance).filter { it.symbol.library == instance.symbol.library }
        if (successors.count() == 1) {
            val candidate = successors.first()
            println("    -> %s".format(candidate))
            resolver.resolve(candidate)
        } else if (successors.isEmpty()) {
            println("    -> no candidates")
        } else {
            println("    -> multiple candidates: %s".format(successors.joinToString { it.symbol.name }))
            if (resolver.areWeaklyResolvable(successors)) {
                resolver.resolveWeakly(successors)
            }
        }
    }

    private fun checkPredecessor(instance: SymbolInstance, addressMap: AddressMap, resolver: SymbolResolver) {
    }
}

class SymbolScanner(private val symbolDB: SymbolDatabase) : SymbolResolver {
    private var addressMap = AddressMap(listOf())
    private var symbolMap = SymbolMap(listOf())
    private val actions = ArrayDeque<ResolutionAction>()
    private val unknownVariants = mutableMapOf<UInt, UnknownSymbol>()
    private val resolutionStatus = mutableMapOf<UInt, ResolutionStatus>()

    fun scan(memory: ProgramMemory): ScanResult {
        scanCandidates(memory)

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

    override fun discard(address: UInt) {
        println(" ...discarded %06X.".format(address.toLong()))
        resolutionStatus[address] = ResolutionStatus.DISCARDED
    }

    override fun resolveWeakly(instances: Collection<SymbolInstance>) {
        println(" ...resolving weakly.".format(instances.first().address.toLong()))
        val representative = instances.first()
        addressMap.retainAll(instances)
        addressMap.resolve(representative.address) { discard(it.address) }
        actions.add(CheckDependenciesAction(representative))
        if (instances.all { it.symbol.library == instances.first().symbol.library }) {
            actions.add(CheckAdjacentAction(representative))
        }
        instances.forEach { resolutionStatus[it.address] = ResolutionStatus.WEAKLY_RESOLVED }
    }

    override fun resolve(instance: SymbolInstance) {
        if (isResolved(instance)) {
            println(" ...already resolved.".format(instance.address.toLong()))
            return
        }

        println(" ...retain")
        addressMap.retain(instance)
        println(" ...resolve")
        addressMap.resolve(instance.address) { discard(it.address) }
        //removeVariants(instance)
        removeDependentConflicts(instance)
        actions.add(CheckDependenciesAction(instance))
        actions.add(CheckAdjacentAction(instance))
        resolutionStatus[instance.address] = ResolutionStatus.RESOLVED
        println(
            " ...resolved %06X-%06X -> %s.".format(
                instance.address.toLong(),
                instance.end.toLong(),
                instance.symbol.name
            )
        )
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

    private fun remove(instance: SymbolInstance) {
        println(" ...removed %s @ %06X".format(instance.symbol.name, instance.address.toLong()))
        if (addressMap.remove(instance)) {
            actions.add(CheckAddressAction(instance.address))
        }
    }

    /**
     * Scan over the given [ProgramMemory] for [Symbol]s whose hash matches at an address.
     */
    private fun scanCandidates(memory: ProgramMemory) {
        val instances = mutableListOf<SymbolInstance>()
        for (offset in 0u..<memory.size() step 4) {
            val address = memory.toAddress(offset)
            val symbols = symbolDB.scan(memory, offset).map { makeSymbolInstance(memory, address, it) }
                .filter { it.isViable(memory) }
            instances.addAll(symbols)
        }
        println("Found %d symbol instances".format(instances.count()))
        addressMap = AddressMap(instances)
        val addresses = addressMap.addresses().toMutableSet()
        actions.addAll(addresses.map { CheckAddressAction(it) })
        resolutionStatus.putAll(addresses.map { Pair(it, ResolutionStatus.UNRESOLVED) })
        symbolMap = SymbolMap(instances)
    }

    private fun makeSymbolInstance(memory: ProgramMemory, address: UInt, symbol: Symbol): SymbolInstance {
        val startOffset = memory.toOffset(address)
        val dependencies = symbol.resolveDependencies(memory, startOffset)
        var offset = startOffset + symbol.size
        while (memory.readWord(offset) == 0u) offset += 4u
        return SymbolInstance(address, symbol, dependencies, offset - startOffset)
    }
}