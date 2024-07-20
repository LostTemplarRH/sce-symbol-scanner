package dev.losttemplar.symboldb


data class AddressCandidate(val symbol: Symbol, val dependencies: Map<String, UInt>)

class UnresolvedSymbol(val name: String) {
    val candidates = mutableMapOf<UInt, AddressCandidate>()

    fun addCandidate(address: UInt, symbol: Symbol, dependencies: Map<String, UInt>) {
        candidates[address] = AddressCandidate(symbol, dependencies)
    }

    fun hasCandidates(): Boolean = candidates.isNotEmpty()
    fun hasNoCandidates(): Boolean = candidates.isEmpty()
    fun isAmbiguous(): Boolean = candidates.count() > 1

    fun removeCandidate(address: UInt) {
        candidates.remove(address)
    }

    fun hasCandidateAt(address: UInt): Boolean {
        return address in candidates
    }

    fun libraryMatches(address: UInt, library: String): Boolean {
        val candidate = candidates[address] ?: return false
        return candidate.symbol.library == library
    }

    fun dependencyDoesNotMatch(address: UInt, dependency: ResolvedName): Boolean {
        println(
            "    unresolved %s @ %06X, checking %s @ %06X".format(
                name,
                address.toLong(),
                dependency.name,
                dependency.address.toLong()
            )
        )
        val candidate = candidates[address] ?: return false
        val dependencyAddress = candidate.dependencies[dependency.name] ?: return false
        println("    actual dependency is @ %06X".format(dependencyAddress.toLong()))
        return dependencyAddress != dependency.address
    }

    fun getCandidateAddresses(): List<UInt> {
        return candidates.keys.toList()
    }

    fun resolve(address: UInt): ResolvedName {
        val candidate = candidates[address]!!
        return ResolvedName(candidate.symbol, address, candidate.dependencies)
    }
}

enum class ResolvingStatus {
    RESOLVED,
    UNRESOLVED,
    DROPPED,
}

class UnresolvedAddress(val address: UInt, candidates: Iterable<UnresolvedSymbol>) {
    val symbols = mutableListOf<UnresolvedSymbol>()

    init {
        symbols.addAll(candidates)
    }

    constructor(address: UInt) : this(address, mutableListOf<UnresolvedSymbol>()) {}

    fun addCandidate(name: UnresolvedSymbol) {
        symbols.add(name)
    }

    fun getMismatchingCandidates(dependency: ResolvedName): List<UnresolvedSymbol> {
        return symbols.filter { it.dependencyDoesNotMatch(address, dependency) }.toList()
    }

    fun getCandidatesFromLibrary(library: String): List<UnresolvedSymbol> {
        return symbols.filter { it.libraryMatches(address, library) }.toList()
    }

    fun resolve(): ResolvedName {
        assert(symbols.count() == 1)
        return symbols.first().resolve(address)
    }

    fun resolve(unresolvedSymbol: UnresolvedSymbol): ResolvedName {
        assert(unresolvedSymbol in symbols)
        return unresolvedSymbol.resolve(address)
    }

    fun removeCandidate(symbol: UnresolvedSymbol) {
        symbols.remove(symbol)
    }

    fun status(): ResolvingStatus {
        return if (symbols.count() == 1) {
            ResolvingStatus.RESOLVED
        } else if (symbols.isEmpty()) {
            ResolvingStatus.DROPPED
        } else {
            ResolvingStatus.UNRESOLVED
        }
    }
}

class ResolvedName(val name: String, val address: UInt) {
    var symbol: Symbol? = null
    var dependencies = mapOf<String, UInt>()

    constructor(symbol: Symbol, address: UInt, dependencies: Map<String, UInt>) : this(symbol.name, address) {
        this.symbol = symbol
        this.dependencies = dependencies
    }
}

data class Interval(val a: UInt, val b: UInt) {
    val start = minOf(a, b)
    val end = maxOf(a, b)
    val length get() = end - start

    fun extend(value: UInt): Interval = Interval(minOf(start, value), maxOf(end, value))
    fun merge(interval: Interval): Interval = Interval(minOf(start, interval.start), maxOf(end, interval.end))
    fun contains(value: UInt): Boolean = value >= start && value < end
    fun overlap(interval: Interval): Boolean = start <= interval.end && interval.start <= end
}

class SymbolScanner(private val symbolDB: SymbolDatabase) {
    private val unresolvedAddresses = mutableMapOf<UInt, UnresolvedAddress>()
    private val unresolvedSymbols = mutableMapOf<String, UnresolvedSymbol>()
    private val dependentAddresses = mutableMapOf<String, MutableSet<UInt>>()
    private val libraryRegions = mutableMapOf<String, Interval>()

    private val resolvedNames = mutableMapOf<String, ResolvedName>()
    private val newlyResolved = ArrayDeque<ResolvedName>()

    fun getResolvedNames(): Map<String, ResolvedName> = resolvedNames

    fun scan(memory: ProgramMemory) {
        scanCandidates(memory)
        while (newlyResolved.isNotEmpty()) {
            println("%d newly resolved names".format(newlyResolved.count()))
            val symbols = newlyResolved.toList()
            newlyResolved.clear()
            updateLibraryRegions(symbols)
            resolveDependencies(symbols)
            disambiguateDependents(symbols)
            disambiguateByLibrary()
        }
        println(
            "%d unresolved names and %d unresolved addresses left".format(
                unresolvedSymbols.count(),
                unresolvedAddresses.count()
            )
        )
        for ((address, unresolved) in unresolvedAddresses) {
            println("%06X: %s".format(address.toLong(), unresolved.symbols.joinToString { v -> v.name }))
        }
        for ((name, unresolved) in unresolvedSymbols) {
            println("%s: %s".format(name, unresolved.getCandidateAddresses().joinToString { v -> v.toHexString() }))
        }
        for ((library, region) in libraryRegions) {
            println("%s: %06X - %06X".format(library, region.start.toLong(), region.end.toLong()))
        }
    }

    private fun updateLibraryRegions(names: List<ResolvedName>) {
        for (resolved in names) {
            val symbol = resolved.symbol ?: continue
            val library = symbol.library
            val symbolInterval = Interval(resolved.address, resolved.address + symbol.size)
            if (library in libraryRegions) {
                libraryRegions[library] =
                    libraryRegions[library]!!.merge(symbolInterval)
            } else {
                libraryRegions[library] = symbolInterval
            }
        }
    }

    private class LibraryAdjacency(val address: UInt, val before: String?, val after: String?)
    private class LibraryMatch(val address: UInt, val library: String)

    private fun disambiguateByLibrary() {
        val sortedAddresses = unresolvedAddresses.keys.sorted().toList()

        val adjacentLibraries = mutableListOf<LibraryAdjacency>()
        val matchingLibraries = mutableListOf<LibraryMatch>()

        for (address in sortedAddresses) {
            var before: Pair<UInt, String>? = null
            var after: Pair<UInt, String>? = null
            for ((library, region) in libraryRegions) {
                if (region.contains(address)) {
                    matchingLibraries.add(LibraryMatch(address, library))
                    break
                }
                if (address >= region.end) {
                    val distance = address - region.end
                    if (before == null || distance < before.first) {
                        before = Pair(distance, library)
                    }
                } else if (address < region.start) {
                    val distance = region.start - address
                    if (after == null || distance < after.first) {
                        after = Pair(distance, library)
                    }
                }
            }

            if (before != null || after != null) {
                adjacentLibraries.add(LibraryAdjacency(address, before?.second, after?.second))
            }
        }

        for (match in matchingLibraries) {
            resolveAddressForLibrary(match.address, match.library)
        }
        for (adjacency in adjacentLibraries) {
            println("address %06X adjacent to".format(adjacency.address.toLong()))
            if (adjacency.before != null) {
                println(
                    "  library %s (ending at %06X)".format(
                        adjacency.before,
                        libraryRegions[adjacency.before]!!.end.toLong()
                    )
                )
            }
            if (adjacency.after != null) {
                println(
                    "  library %s (starting at %06X)".format(
                        adjacency.after,
                        libraryRegions[adjacency.after]!!.start.toLong()
                    )
                )
            }
        }
    }

    private fun resolveAddressForLibrary(address: UInt, library: String) {
        val unresolvedAddress = unresolvedAddresses[address] ?: return
        val candidates = unresolvedAddress.getCandidatesFromLibrary(library)
        if (candidates.count() == 1) {
            println(
                "resolving %06X with symbol %s in library %s".format(
                    address.toLong(),
                    candidates.first().name,
                    library
                )
            )
            resolveAddress(unresolvedAddress, candidates.first())
        } else {
            println(
                "ambiguous library resolution: %s (%s)".format(
                    candidates.joinToString { it.name }.toString(),
                    library
                )
            )
        }
    }

    private fun resolveDependencies(symbols: List<ResolvedName>) {
        for (resolved in symbols) {
            if (resolved.symbol == null) {
                println("%s not in database".format(resolved.name))
                // The resolved name has no associated symbol in the database
                // (it's likely an unknown variant of the symbol).
                continue
            }

            //observer.onStartDependencyCheck(resolved)
            val dependencies = resolved.dependencies
            println(
                "Dependencies of %s: %s".format(
                    resolved.name,
                    dependencies.values.joinToString(", ") { v -> v.toHexString() })
            )
            for ((name, address) in dependencies) {
                resolveName(name, address) ?: continue
            }
            //observer.onFinishDependencyCheck()
        }
    }

    private fun resolveName(name: String, address: UInt): ResolvedName? {
        println("resolving name %s with address %06X".format(name, address.toLong()))

        if (name in resolvedNames) {
            println("  already resolved: %06X".format(resolvedNames[name]!!.address.toLong()))
            return null
        }

        val unresolvedDependency = unresolvedSymbols[name]
        return if (unresolvedDependency != null) {
            println("  name in database")
            resolveSymbol(unresolvedDependency, address)
        } else {
            // No candidates were found
            println("  name not in database")
            resolveSymbol(name, address)
        }
    }

    private fun removeUnresolvedAddress(address: UInt) {
        val unresolvedAddress = unresolvedAddresses[address] ?: return
        for (symbol in unresolvedAddress.symbols) {
            symbol.removeCandidate(address)
            if (symbol.hasNoCandidates()) {
                unresolvedSymbols.remove(symbol.name)
            }
        }
        unresolvedAddresses.remove(address)
    }

    private fun markResolved(resolved: ResolvedName) {
        if (resolved.symbol != null) {
            val startAddress = resolved.address
            val endAddress = startAddress + resolved.symbol!!.size
            for (address in startAddress..<endAddress step 4) {
                removeUnresolvedAddress(address)
            }
        }
        // actually, some names can have multiple instances...
        resolvedNames[resolved.name] = resolved
        newlyResolved.add(resolved)
        println("Resolved %s at %06X".format(resolved.name, resolved.address.toLong()))

    }

    /**
     * Resolves an UnresolvedAddress with one of its candidate UnresolvedNames.
     */
    private fun resolveAddress(unresolvedAddress: UnresolvedAddress, symbol: UnresolvedSymbol) {
        val resolved = unresolvedAddress.resolve(symbol)
        markResolved(resolved)
    }

    /**
     * Resolves an UnresolvedAddress if it only has a single candidate.
     */
    private fun resolveAddress(address: UInt) {
        val unresolvedAddress = unresolvedAddresses[address] ?: return
        assert(unresolvedAddress.status() == ResolvingStatus.RESOLVED)
        if (unresolvedAddress.symbols.first().isAmbiguous()) return
        resolveAddress(unresolvedAddress, unresolvedAddress.symbols.first())
    }

    /**
     * Marks a name resolved without an associated Symbol.
     */
    private fun resolveSymbol(name: String, address: UInt): ResolvedName {
        val resolved = ResolvedName(name, address)
        markResolved(resolved)
        return resolved
    }

    /**
     * Resolves an UnresolvedName given an address; this is not necessarily one of its candidates.
     */
    private fun resolveSymbol(unresolved: UnresolvedSymbol, address: UInt): ResolvedName {
        val resolved = if (unresolved.hasCandidateAt(address)) {
            println("  address is already a candidate for the name")
            resolveSymbolWithCandidate(unresolved, unresolvedAddresses[address]!!)
        } else {
            println(
                "  address is NOT already a candidate for the name (%s)".format(
                    unresolved.getCandidateAddresses().joinToString { v -> v.toHexString() })
            )
            // cannot associate a symbol definition...
            resolveSymbol(unresolved.name, address)
        }
        markResolved(resolved)
        return resolved
    }

    private fun resolveSymbolWithCandidate(
        unresolvedName: UnresolvedSymbol,
        unresolvedAddress: UnresolvedAddress
    ): ResolvedName {
        // TODO:
        // - remove candidate from unresolved symbol
        // - (if unique) remove unresolved symbol -> remove from associated unresolved addresses
        return unresolvedName.resolve(unresolvedAddress.address)
    }

    private fun disambiguateDependents(symbols: List<ResolvedName>) {
        for (resolved in symbols) {
            val rawAddresses = dependentAddresses[resolved.name] ?: continue
            println(
                "Disambiguate dependents of %s: %s".format(
                    resolved.name,
                    rawAddresses.joinToString { v -> v.toHexString() })
            )
            for (rawAddress in rawAddresses) {
                val address = unresolvedAddresses[rawAddress] ?: continue
                resolveDependency(address, resolved)
            }
        }
    }

    private fun resolveDependency(address: UnresolvedAddress, resolved: ResolvedName) {
        val mismatches = address.getMismatchingCandidates(resolved)
        println(
            "  %06X: %s (mismatches %s)".format(
                address.address.toLong(),
                address.symbols.joinToString { v -> v.name },
                mismatches.joinToString { v -> v.name })
        )
        for (mismatch in mismatches) {
            address.removeCandidate(mismatch)
            mismatch.removeCandidate(address.address)
            if (mismatch.hasNoCandidates()) {
                unresolvedSymbols.remove(mismatch.name)
            }
        }
        if (address.status() == ResolvingStatus.RESOLVED) {
            resolveAddress(address.address)
        } else if (address.status() == ResolvingStatus.DROPPED) {
            unresolvedAddresses.remove(address.address)
        }
    }

    private fun scanCandidates(memory: ProgramMemory) {
        var offset = 0u
        val resolvedAddresses = mutableListOf<UInt>()
        while (offset < memory.size()) {
            val symbols = symbolDB.scan(memory, offset).filter { it.size >= 12u }.toList()
            if (symbols.isNotEmpty()) {
                println("%06X: found candidates %s".format(offset.toLong(), symbols.joinToString(", ")))

                val address = UnresolvedAddress(memory.toAddress(offset))
                for (symbol in symbols) {
                    val unresolved = unresolvedSymbols.getOrPut(symbol.name) { UnresolvedSymbol(symbol.name) }
                    val dependencies = symbol.resolveDependencies(memory, offset)
                    unresolved.addCandidate(address.address, symbol, dependencies)
                    address.addCandidate(unresolved)
                    for ((name, _) in dependencies) {
                        dependentAddresses.getOrPut(name) { mutableSetOf() }.add(address.address)
                    }
                }
                unresolvedAddresses[address.address] = address
                if (address.status() == ResolvingStatus.RESOLVED && symbols.first().size >= 16u) {
                    resolvedAddresses.add(address.address)
                }
            }
            offset += 4u
        }
        for (address in resolvedAddresses) {
            resolveAddress(address)
        }
    }
}