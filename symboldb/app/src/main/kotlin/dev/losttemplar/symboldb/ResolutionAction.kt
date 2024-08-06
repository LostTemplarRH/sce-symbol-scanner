package dev.losttemplar.symboldb

interface ResolutionAction {
    fun execute(addressMap: AddressMap, resolver: SymbolResolver)
}

interface SymbolResolver {
    fun addAction(action: ResolutionAction)
    fun discard(address: UInt)
    fun remove(instance: SymbolInstance, reason: StatusReason)
    fun resolve(instance: SymbolInstance, reason: StatusReason)
    fun resolveUnknown(name: String, start: UInt, end: UInt)
    fun resolveWeakly(instances: Collection<SymbolInstance>)
    fun resolutionStatus(address: UInt): ResolutionStatus
    fun isResolvable(instance: SymbolInstance): Boolean
    fun areWeaklyResolvable(instances: Iterable<SymbolInstance>): Boolean
}

class CheckAddressAction(private val address: UInt) : ResolutionAction {
    override fun execute(addressMap: AddressMap, resolver: SymbolResolver) {
        logger.debug { "Checking address %06X".format(address.toLong()) }
        val info = addressMap.getAddressInfo(address) ?: return
        logger.debug { " ...with symbols %s".format(info.symbols.joinToString(",") { it.symbol.name }) }
        if (info.symbols.isEmpty()) {
            resolver.discard(address)
        } else if (info.symbols.count() == 1) {
            if (resolver.resolutionStatus(address) == ResolutionStatus.RESOLVED) return
            val instance = info.symbols.first()
            if (resolver.isResolvable(instance)) {
                resolver.resolve(instance, StatusReason.ConfidentMatch)
            }
        } else {
            if (resolver.resolutionStatus(address) == ResolutionStatus.WEAKLY_RESOLVED) return
            if (resolver.areWeaklyResolvable(info.symbols)) {
                resolver.resolveWeakly(info.symbols)
            }
        }
    }
}

/*
class CheckAddressDependenciesAction(private val address: UInt, private val symbolMap: SymbolMap) : ResolutionAction {
    override fun execute(addressMap: AddressMap, resolver: SymbolResolver) {
        if (resolver.resolutionStatus(address) == ResolutionStatus.RESOLVED) return
        val candidates = addressMap.getAddressInfo(address)?.symbols ?: return
        val toRemove = mutableListOf<SymbolInstance>()
        for (candidate in candidates) {
            if (candidate.dependencies.isEmpty()) continue

            var allSatisfied = true
            for ((name, address) in candidate.dependencies) {
                val dependency = symbolMap.getInstance(name, address)
                if (dependency == null) {
                    allSatisfied = false
                    break
                }
            }
            if (!allSatisfied) {
                toRemove.add(candidate)
            }
        }
        toRemove.forEach { resolver.remove(it) }
    }
}
*/

class ResolveAction(private val instance: SymbolInstance, private val reason: StatusReason) : ResolutionAction {
    override fun execute(addressMap: AddressMap, resolver: SymbolResolver) {
        resolver.resolve(instance, reason)
    }
}

class CheckDependenciesAction(private val instance: SymbolInstance) : ResolutionAction {
    override fun execute(addressMap: AddressMap, resolver: SymbolResolver) {
        logger.debug { "Try resolving dependencies of %s...".format(instance) }
        for ((name, dependency) in instance.dependencies) {
            logger.debug {
                "  ...try resolving dependency %s @ %06X".format(
                    name, dependency.address.toLong()
                )
            }
            val info = addressMap.getAddressInfo(dependency.address)
            val instances = info?.symbols?.filter { it.symbol.name == name } ?: listOf()
            if (instances.isEmpty()) {
                //println("    -> unknown variant".format(name, address.toLong()))
                //resolver.resolveUnknown(name, address, address + 8u)
                throw AssertionError("unresolved dependency; should not happen")
            } else if (instances.count() > 1) {
                if (differOnlyInLibrary(instances)) {
                    resolver.resolveWeakly(instances)
                } else {
                    logger.debug { "More than one dependency of $instance matches:" }
                    instances.forEach { logger.debug { "- $it" } }
                    throw AssertionError("ambiguous dependence; should not happen")
                }
            } else {
                resolver.resolve(instances.first(), StatusReason.CallerResolved)
            }
        }
    }

    private fun differOnlyInLibrary(instances: Collection<SymbolInstance>): Boolean {
        val repr = instances.first()
        return instances.all { it.dependencies == repr.dependencies && it.symbol.hash.contentEquals(repr.symbol.hash) && it.symbol.variantHash == repr.symbol.variantHash }
    }
}

class CheckAdjacentAction(private val instance: SymbolInstance) : ResolutionAction {
    override fun execute(addressMap: AddressMap, resolver: SymbolResolver) {
        checkSuccessor(instance, addressMap, resolver)
        checkPredecessor(instance, addressMap, resolver)
    }

    private fun checkSuccessor(instance: SymbolInstance, addressMap: AddressMap, resolver: SymbolResolver) {
        if (isAtLeastWeaklyResolved(resolver.resolutionStatus(instance.address + instance.actualSize))) return
        logger.debug { "  try resolving successor @ %08X".format(instance.end.toLong()) }
        val successors = addressMap.getSuccessors(instance).filter { it.symbol.library == instance.symbol.library }
        if (successors.count() == 1) {
            val candidate = successors.first()
            logger.debug { "    -> %s".format(candidate) }
            resolver.resolve(candidate, StatusReason.AdjacentLibrary)
        } else if (successors.isEmpty()) {
            logger.debug { "    -> no candidates" }
        } else {
            logger.debug { "    -> multiple candidates: %s".format(successors.joinToString { it.symbol.name }) }
            if (resolver.areWeaklyResolvable(successors)) {
                resolver.resolveWeakly(successors)
            }
        }
    }

    private fun checkPredecessor(instance: SymbolInstance, addressMap: AddressMap, resolver: SymbolResolver) {
    }
}

