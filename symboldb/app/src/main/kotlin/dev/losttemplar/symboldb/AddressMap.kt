package dev.losttemplar.symboldb

import java.util.*


class AddressInstance(val address: UInt) {
    val symbols = mutableSetOf<SymbolInstance>()
}

interface AddressMapObserver {
    fun addressAdded(addressInstance: AddressInstance)
    fun addressRemoved(addressInstance: AddressInstance)
    fun addressSymbolRemoved(addressInstance: AddressInstance, instance: SymbolInstance)
}

class AddressMap(instances: Iterable<SymbolInstance>) {
    private data class LinkedAddressInfo(val info: AddressInstance) {
        var previous: LinkedAddressInfo? = null
        var next: LinkedAddressInfo? = null
    }

    private val addresses = TreeMap<UInt, LinkedAddressInfo>()
    private val endingAt = mutableMapOf<UInt, MutableSet<SymbolInstance>>()

    init {
        var last: LinkedAddressInfo? = null
        for (instance in instances.sortedBy { it.address }) {
            endingAt.getOrPut(instance.end) { mutableSetOf() }.add(instance)

            if (last == null) {
                last = LinkedAddressInfo(AddressInstance(instance.address))
                last.info.symbols.add(instance)
                addresses[instance.address] = last
                continue
            }
            if (instance.address == last.info.address) {
                last.info.symbols.add(instance)
                continue
            }

            val new = LinkedAddressInfo(AddressInstance(instance.address))
            new.info.symbols.add(instance)
            new.previous = last
            last.next = new
            addresses[instance.address] = new
            last = new
        }
    }

    fun getAddressInfo(address: UInt): AddressInstance? = addresses[address]?.info

    fun getSuccessors(instance: SymbolInstance): List<SymbolInstance> {
        return addresses[instance.end]?.info?.symbols?.toList() ?: listOf()
    }

    fun getPredecessors(instance: SymbolInstance): Set<SymbolInstance> {
        return endingAt[instance.start] ?: setOf()
    }

    /**
     * Remove all symbols that overlap with any symbol starting at the given address.
     */
    fun removeRange(start: UInt, end: UInt, onRemove: (AddressInstance) -> Unit) {
        val info = addresses[start]!!
        var current: LinkedAddressInfo? = info
        val previous = info.previous
        while (current != null && current.info.address >= start && current.info.address < end) {
            onRemove(current.info)
            addresses.remove(current.info.address)
            for (symbol in current.info.symbols) {
                endingAt[symbol.end]!!.remove(symbol)
            }
            current = current.next
        }
        val next = current
        if (previous != null) previous.next = next
        if (next != null) next.previous = next
    }

    fun remove(instance: SymbolInstance): AddressInstance? {
        val current = addresses[instance.address] ?: return null
        current.info.symbols.remove(instance)
        endingAt[instance.end]!!.remove(instance)
        return current.info
    }

    fun forEach(start: UInt, end: UInt, f: (AddressInstance) -> Unit) {
        val (_, info) = addresses.floorEntry(start) ?: return
        var current: LinkedAddressInfo? = info
        while (current != null && current.info.address >= start && current.info.address < end) {
            f(current.info)
            current = current.next
        }
    }

    fun forEach(f: (AddressInstance) -> Unit) {
        addresses.forEach { f(it.value.info) }
    }
}
