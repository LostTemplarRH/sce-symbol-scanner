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
    fun execute(instance: SymbolInstance, addressMap: AddressMap, resolver: SymbolResolver)
}

interface SymbolResolver {
    fun resolve(instance: SymbolInstance)
    fun resolveUnknown(name: String, start: UInt, end: UInt)
    fun resolveWeakly(instances: Iterable<SymbolInstance>)
    fun resolutionStatus(address: UInt): ResolutionStatus
}

class CheckDependenciesAction : ResolutionAction {
    override fun execute(instance: SymbolInstance, addressMap: AddressMap, resolver: SymbolResolver) {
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

class CheckAdjacentAction : ResolutionAction {
    override fun execute(instance: SymbolInstance, addressMap: AddressMap, resolver: SymbolResolver) {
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
            resolver.resolveWeakly(successors)
        }
    }

    private fun checkPredecessor(instance: SymbolInstance, addressMap: AddressMap, resolver: SymbolResolver) {
    }
}

class SymbolScanner(private val symbolDB: SymbolDatabase) : SymbolResolver {
    private var addressMap = AddressMap(listOf())
    private var symbolMap = SymbolMap(listOf())

    private val actions = ArrayDeque<Pair<SymbolInstance, ResolutionAction>>()
    private var newlyModified = mutableSetOf<UInt>()
    private val alreadyResolved = mutableSetOf<SymbolInstance>()
    private val weaklyResolved = mutableSetOf<SymbolInstance>()

    private val unknownVariants = mutableMapOf<UInt, UnknownSymbol>()
    private val resolutionStatus = mutableMapOf<UInt, ResolutionStatus>()

    fun scan(memory: ProgramMemory): ScanResult {
        scanCandidates(memory)

        while (newlyModified.isNotEmpty() || actions.isNotEmpty()) {
            println("%d newly modified addresses".format(newlyModified.count()))
            while (newlyModified.isNotEmpty()) {
                val addresses = newlyModified.toList()
                newlyModified.clear()
                for (address in addresses) {
                    checkAddress(address)
                }
            }

            while (actions.isNotEmpty()) {
                val doNow = actions.toList()
                actions.clear()
                for ((instance, action) in doNow) {
                    //action.execute(instance, addressMap, this)
                }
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

    private fun checkAddress(address: UInt) {
        println("Checking address %06X".format(address.toLong()))
        val info = addressMap.getAddressInfo(address) ?: return
        println(" ...with symbols %s".format(info.symbols.joinToString(",") { it.symbol.name }))
        if (info.symbols.isEmpty()) {
            discard(address)
        } else if (info.symbols.count() == 1) {
            val instance = info.symbols.first()
            if (isResolvable(instance)) {
                resolve(instance)
            }
        } else {
            if (areWeaklyResolvable(info.symbols)) {
                resolveWeakly(info.symbols)
            }
        }
    }

    private fun discard(address: UInt) {
        println(" ...discarded.".format(address.toLong()))
        resolutionStatus[address] = ResolutionStatus.DISCARDED
    }

    private fun isResolvable(instance: SymbolInstance): Boolean = instance.symbol.staticSize() >= 8u * 16u
    private fun areWeaklyResolvable(instances: Iterable<SymbolInstance>): Boolean {
        return isResolvable(instances.first()) && instances.all { it.actualSize == instances.first().actualSize && it.dependencies == instances.first().dependencies }
    }

    override fun resolveWeakly(instances: Iterable<SymbolInstance>) {
        println(" ...resolving weakly.".format(instances.first().address.toLong()))
        addressMap.resolve(instances.first().address)
        actions.add(Pair(instances.first(), CheckDependenciesAction()))
        if (instances.all { it.symbol.library == instances.first().symbol.library }) {
            actions.add(Pair(instances.first(), CheckAdjacentAction()))
        }
        for (instance in instances) {
            if (weaklyResolved.contains(instance)) continue
            weaklyResolved.add(instance)
            resolutionStatus[instance.address] = ResolutionStatus.WEAKLY_RESOLVED
        }
    }

    override fun resolve(instance: SymbolInstance) {
        if (alreadyResolved.contains(instance)) return
        println(" ...resolving.".format(instance.address.toLong()))
        addressMap.resolve(instance.address)
        removeVariants(instance)
        actions.add(Pair(instance, CheckDependenciesAction()))
        actions.add(Pair(instance, CheckAdjacentAction()))
        alreadyResolved.add(instance)
        resolutionStatus[instance.address] = ResolutionStatus.RESOLVED
    }

    override fun resolveUnknown(name: String, start: UInt, end: UInt) {
        unknownVariants[start] = UnknownSymbol(name, 8u)
        addressMap.clear(start, end)
    }

    override fun resolutionStatus(address: UInt): ResolutionStatus =
        resolutionStatus[address] ?: ResolutionStatus.DISCARDED

    private fun removeVariants(instance: SymbolInstance) {
        if (instance.symbol.scope == SymbolScope.GLOBAL) {
            for (variant in symbolMap.getVariants(instance)) {
                remove(variant)
                for (dependent in symbolMap.getDependents(variant)) {
                    remove(dependent)
                }
            }
        }
    }

    private fun remove(instance: SymbolInstance) {
        addressMap.remove(instance)
        weaklyResolved.remove(instance)
        newlyModified.add(instance.address)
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
        newlyModified = addressMap.addresses().toMutableSet()
        resolutionStatus.putAll(newlyModified.map { Pair(it, ResolutionStatus.UNRESOLVED) })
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