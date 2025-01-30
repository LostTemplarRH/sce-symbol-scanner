package dev.losttemplar.symboldb

enum class TreePosition {
    First,
    Middle,
    Last,
    Only,
}

data class TreeLine(val groupPosition: TreePosition, val entryPosition: TreePosition, val address: UInt, val symbol: ResolvedSymbol)

class AddressEntry(val start: UInt, val symbols: List<ResolvedSymbol>) {
    val end: UInt get() = start + symbols.maxOf { it.actualSize }
}

class AddressRange(val entries: List<AddressEntry>) {
    val start: UInt get() = entries.first().start
    val end: UInt get() = entries.last().end
}

class AddressTree(val ranges: List<AddressRange>) {
    fun toLines(): List<TreeLine> {
        val lines = mutableListOf<TreeLine>()
        for (range in ranges) {
            range.entries.forEachIndexed { index, entry ->
                val groupPosition = determinePosition(index, range.entries.size)
                entry.symbols.forEachIndexed { index, symbol ->
                    val entryPosition = determinePosition(index, entry.symbols.size)
                    lines.add(TreeLine(groupPosition, entryPosition, entry.start, symbol))
                }
            }
        }
        return lines
    }

    private fun determinePosition(index: Int, size: Int): TreePosition {
        if (size == 1) return TreePosition.Only
        return if (index == 0) TreePosition.First else if (index == size - 1) TreePosition.Last else TreePosition.Middle
    }
}

class ScanResultGrouper {

    fun group(result: ScanResult): AddressTree {
        val entries = result.resolved.map { (address, symbols) -> AddressEntry(address, symbols) }.sortedBy { it.start }
        val ranges = mutableListOf<List<AddressEntry>>()
        var currentRange = mutableListOf<AddressEntry>()
        var currentEnd: Long = -1
        for (entry in entries) {
            if (entry.start.toLong() > currentEnd) {
                ranges.add(currentRange)
                currentRange = mutableListOf(entry)
            } else {
                currentRange.add(entry)
            }
            currentEnd = entry.end.toLong()
        }
        if (currentRange.isNotEmpty()) ranges.add(currentRange)
        val addressRanges = ranges.map { AddressRange(it) }
        return AddressTree(addressRanges)
    }

}

