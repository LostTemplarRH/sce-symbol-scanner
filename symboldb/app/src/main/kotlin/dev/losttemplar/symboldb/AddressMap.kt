package dev.losttemplar.symboldb

import java.util.*

class SymbolInstance(
    val address: UInt,
    val symbol: Symbol,
    val dependencies: Map<String, UInt>,
    val actualSize: UInt = symbol.size
) {
    val start: UInt get() = address
    val end: UInt get() = address + actualSize

    fun isViable(memory: ProgramMemory): Boolean {
        for ((name, address) in dependencies) {
            if (memory.isNotExecutable(address)) {
                return false
            }
        }
        return true
    }

    override fun toString(): String = "0x%06X - 0x%06X  %s".format(start.toLong(), end.toLong(), symbol.name)
}

enum class ResolutionStatus {
    UNRESOLVED,
    WEAKLY_RESOLVED,
    RESOLVED,
    DISCARDED,
}

fun isAtLeastWeaklyResolved(status: ResolutionStatus): Boolean =
    status == ResolutionStatus.RESOLVED || status == ResolutionStatus.WEAKLY_RESOLVED

fun isUnresolved(status: ResolutionStatus): Boolean = status == ResolutionStatus.UNRESOLVED


class AddressInfo(val address: UInt) {
    val symbols = mutableSetOf<SymbolInstance>()
}

class AddressMap(instances: Iterable<SymbolInstance>) {
    private data class LinkedAddressInfo(val info: AddressInfo) {
        var previous: LinkedAddressInfo? = null
        var next: LinkedAddressInfo? = null
    }

    private val addresses = TreeMap<UInt, LinkedAddressInfo>()

    init {
        var last: LinkedAddressInfo? = null
        for (instance in instances.sortedBy { it.address }) {
            if (last == null) {
                last = LinkedAddressInfo(AddressInfo(instance.address))
                last.info.symbols.add(instance)
                addresses[instance.address] = last
                continue
            }
            if (instance.address == last.info.address) {
                last.info.symbols.add(instance)
                continue
            }

            val new = LinkedAddressInfo(AddressInfo(instance.address))
            new.info.symbols.add(instance)
            new.previous = last
            last.next = new
            addresses[instance.address] = new
            last = new
        }
    }

    fun getAddressInfo(address: UInt): AddressInfo? = addresses[address]?.info

    fun entryAddresses(): List<UInt> = addresses.keys.toList()

    fun symbolCount(address: UInt): UInt {
        val info = addresses[address]?.info ?: return 0u
        return info.symbols.count().toUInt()
    }

    fun getSuccessors(instance: SymbolInstance): List<SymbolInstance> {
        return addresses[instance.end]?.info?.symbols?.toList() ?: listOf()
    }

    fun getPredecessors(instance: SymbolInstance): List<SymbolInstance> {
        return listOf()
    }

    /**
     * Remove all symbols that overlap with any symbol starting at the given address.
     */
    fun resolve(address: UInt, onRemove: (info: AddressInfo) -> Unit) {
        val info = addresses[address] ?: return
        val size = info.info.symbols.maxOf { it.actualSize }
        val end = info.info.address + size
        var current: LinkedAddressInfo? = info.next
        val previous = info.previous
        while (current != null && current.info.address >= address && current.info.address < end) {
            onRemove(current.info)
            addresses.remove(current.info.address)
            current = current.next
        }
        val next = current
        if (previous != null) previous.next = next
        if (next != null) next.previous = next
    }

    fun clear(start: UInt, end: UInt) {
        val (_, info) = addresses.floorEntry(start) ?: return
        var current: LinkedAddressInfo? = info
        val previous = info.previous
        while (current != null && current.info.address >= start && current.info.address < end) {
            addresses.remove(current.info.address)
            current = current.next
        }
        val next = current
        if (previous != null) previous.next = next
        if (next != null) next.previous = next
    }

    fun get(start: UInt, end: UInt): List<SymbolInstance> {
        val (_, info) = addresses.floorEntry(start) ?: return listOf()
        var current: LinkedAddressInfo? = info
        val result = mutableListOf<SymbolInstance>()
        while (current != null && current.info.address >= start && current.info.address < end) {
            result.addAll(current.info.symbols)
            current = current.next
        }
        return result
    }

    fun addresses(): MutableSet<UInt> = addresses.keys

    fun retainAll(instances: Collection<SymbolInstance>): Boolean {
        if (instances.isEmpty()) return false
        val info = addresses[instances.first().address] ?: return false
        return info.info.symbols.retainAll(instances)
    }

    fun retain(instance: SymbolInstance): Boolean {
        val info = addresses[instance.address] ?: return false
        return info.info.symbols.retainAll(listOf(instance))
    }

    fun remove(instance: SymbolInstance): Boolean {
        val current = addresses[instance.address] ?: return false
        current.info.symbols.remove(instance)
        if (current.info.symbols.isEmpty()) {
            val previous = current.previous
            val next = current.next
            addresses.remove(instance.address)
            if (previous != null) previous.next = next
            if (next != null) next.previous = previous
        }
        return true
    }
}
