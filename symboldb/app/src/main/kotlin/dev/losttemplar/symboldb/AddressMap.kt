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

    fun resolve(address: UInt) {
        val info = addresses[address] ?: return
        val size = info.info.symbols.maxOf { it.actualSize }
        val end = address + size
        var current: LinkedAddressInfo? = info.next
        val previous = info.previous
        while (current != null && current.info.address >= address && current.info.address < end) {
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

    fun remove(instance: SymbolInstance): UInt {
        val current = addresses[instance.address] ?: return 0u
        current.info.symbols.remove(instance)
        val count = current.info.symbols.count().toUInt()
        if (current.info.symbols.isEmpty()) {
            val previous = current.previous
            val next = current.next
            addresses.remove(instance.address)
            if (previous != null) previous.next = next
            if (next != null) next.previous = previous
        }
        return count
    }

    /*
    fun getResult(): Pair<Map<UInt, ResolvedSymbol>, Map<UInt, List<UnresolvedSymbol>>> {
        val resolved = mutableMapOf<UInt, ResolvedSymbol>()
        val unresolved = mutableMapOf<UInt, MutableList<UnresolvedSymbol>>()
        var index = 0
        while (index < addresses.count()) {
            val address = addresses[index]
            if (address.isResolved() && address.symbols.isNotEmpty()) {
                resolved[address.address] =
                    ResolvedSymbol(address.symbols.first().symbol, address.symbols.first().actualSize)
                index += address.symbols.first().actualSize.toInt() / 4
            } else {
                unresolved.getOrPut(address.address) { mutableListOf() }
                    .addAll(address.symbols.map { UnresolvedSymbol(it.symbol, it.actualSize) })
                index += 1
            }
        }
        return Pair(resolved, unresolved)
    }

     */
}

