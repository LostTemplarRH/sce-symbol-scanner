package dev.losttemplar.symboldb

import java.util.*

class CandidateTracker(instances: Collection<SymbolInstance>) {
    private val addressMap = AddressMap(instances)
    private val resolveCandidates = TreeMap<UInt, MutableSet<SymbolInstance>>()
    private val disambiguateCandidates = mutableSetOf<UInt>()
    private val equivalencies = mutableSetOf<UInt>()

    private val byStatus =
        enumValues<ResolutionStatus>().associateWith { mutableSetOf<SymbolInstance>() }.toMutableMap()

    init {
        byStatus[ResolutionStatus.UNRESOLVED]!!.addAll(instances)
        addressMap.forEach {
            addAddress(it)
            logger.trace {
                "- %07X %s".format(
                    it.address.toLong(),
                    it.symbols.joinToString { instance -> "$instance" })
            }
        }
    }

    constructor() : this(listOf())

    fun hasCandidates(): Boolean = hasResolveCandidates() || hasDisambiguateCandidates()
    fun hasResolveCandidates(): Boolean = resolveCandidates.isNotEmpty()
    fun countResolveCandidates(): UInt = resolveCandidates.count().toUInt()
    fun hasDisambiguateCandidates(): Boolean = disambiguateCandidates.isNotEmpty()

    fun getByStatus(status: ResolutionStatus): Set<SymbolInstance> = byStatus[status]!!

    fun getWeaklyResolved(): Set<UInt> = equivalencies

    fun getNextResolveCandidate(): SymbolInstance {
        val candidate = resolveCandidates.lastEntry().value.first()
        removeFromResolveCandidates(candidate)
        return candidate
    }

    fun getNextDisambiguateCandidate(): UInt {
        val candidate = disambiguateCandidates.first()
        removeFromDisambiguateCandidates(candidate)
        return candidate
    }

    fun getPredecessors(instance: SymbolInstance): Set<SymbolInstance> = addressMap.getPredecessors(instance)
    fun getSuccessors(instance: SymbolInstance): List<SymbolInstance> = addressMap.getSuccessors(instance)
    fun getCandidates(address: UInt): Set<SymbolInstance> = addressMap.getAddressInfo(address)?.symbols ?: setOf()

    private fun addToResolveCandidates(instance: SymbolInstance) {
        resolveCandidates.getOrPut(instance.size) { mutableSetOf() }.add(instance)
        logger.trace { "** added $instance to resolve candidates (%d)".format(resolveCandidates.count()) }
    }

    private fun removeFromResolveCandidates(instance: SymbolInstance) {
        val entry = resolveCandidates[instance.size]
        if (entry != null) {
            entry.remove(instance)
            if (entry.isEmpty()) {
                resolveCandidates.remove(instance.size)
            }
            logger.trace { "** removed $instance from resolve candidates (%d)".format(resolveCandidates.count()) }
        }

    }

    private fun addToDisambiguateCandidates(address: UInt) {
        logger.trace { "** added %07X to disambiguate candidates --".format(address.toLong()) }
        disambiguateCandidates.add(address)
    }

    private fun removeFromDisambiguateCandidates(address: UInt) {
        logger.trace { "** removed %07X from disambiguate candidates --".format(address.toLong()) }
        disambiguateCandidates.remove(address)
    }

    private fun addAddress(addressInstance: AddressInstance) {
        if (addressInstance.symbols.count() == 1) {
            addToResolveCandidates(addressInstance.symbols.first())
        } else {
            addToDisambiguateCandidates(addressInstance.address)
        }
    }

    /*
    fun removeAddress(address: UInt) {
        val addressInstance = addressMap.getAddressInfo(address)!!
        if (addressInstance.symbols.count() == 1) {
            resolveCandidates.remove(addressInstance.symbols.first())
        }
        disambiguateCandidates.remove(addressInstance.address)
    }*/

    fun resolve(instance: SymbolInstance, reason: ResolutionStatusReason) {
        addressMap.removeRange(instance.start, instance.end) {
            removeFromDisambiguateCandidates(instance.address)
            equivalencies.remove(instance.address)
            for (symbol in it.symbols) {
                if (symbol != instance) {
                    symbol.status = SymbolStatus(ResolutionStatus.DISCARDED, ResolutionStatusReason.AddressDiscarded)
                    removeFromResolveCandidates(symbol)
                }
            }
        }
        removeFromResolveCandidates(instance)
        equivalencies.remove(instance.address)
        changeStatus(instance, ResolutionStatus.RESOLVED, reason)
    }

    private fun changeStatus(instance: SymbolInstance, status: ResolutionStatus, reason: ResolutionStatusReason) {
        if (status != instance.status.status) {
            byStatus[instance.status.status]!!.remove(instance)
            byStatus[status]!!.add(instance)
            instance.status = SymbolStatus(status, reason)
        }
    }

    fun remove(instance: SymbolInstance, reason: ResolutionStatusReason) {
        val addressInstance = addressMap.remove(instance) ?: return
        if (addressInstance.symbols.count() == 1) {
            removeFromDisambiguateCandidates(addressInstance.address)
            equivalencies.remove(addressInstance.address)
            addToResolveCandidates(addressInstance.symbols.first())
        } else {
            addToDisambiguateCandidates(addressInstance.address)
        }
        removeFromResolveCandidates(instance)
        changeStatus(instance, ResolutionStatus.DISCARDED, reason)
    }

    fun removeAll(instances: Collection<SymbolInstance>, reason: ResolutionStatusReason) {
        instances.forEach { remove(it, reason) }
    }

    fun retain(instance: SymbolInstance, reason: ResolutionStatusReason) {
        val addressInstance = addressMap.getAddressInfo(instance.address)!!
        val toRemove = addressInstance.symbols.filter { it != instance }.toList()
        toRemove.forEach { remove(it, reason) }
    }

    private fun retainAll(instances: Collection<SymbolInstance>, reason: ResolutionStatusReason) {
        if (instances.isEmpty()) return
        val addressInstance = addressMap.getAddressInfo(instances.first().address)!!
        val toRemove = addressInstance.symbols.filter { !instances.contains(it) }.toList()
        toRemove.forEach { remove(it, reason) }
    }

    fun weaklyResolve(instances: Collection<SymbolInstance>) {
        retainAll(instances, ResolutionStatusReason.AdjacentLibrary)
        equivalencies.add(instances.first().address)
    }
}
