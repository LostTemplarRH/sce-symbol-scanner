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

    fun getCandidateSymbol(address: UInt): Symbol? = candidates[address]?.symbol

    fun hasCandidateAt(address: UInt): Boolean = address in candidates
    fun hasNoCandidateAt(address: UInt): Boolean = !hasCandidateAt(address)

    fun libraryMatches(address: UInt, library: String): Boolean {
        val candidate = candidates[address] ?: return false
        return candidate.symbol.library == library
    }

    fun dependencyDoesNotMatch(address: UInt, dependency: ResolvedName): Boolean {
        println(
            "    unresolved %s @ %06X, checking %s @ %06X".format(
                name, address.toLong(), dependency.name, dependency.address.toLong()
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

    fun resolve(address: UInt): Pair<ResolvedName, List<UInt>> {
        val candidate = candidates[address]!!
        val removed = if (!candidate.symbol.canAppearMultipleTimes) {
            val result = candidates.keys.toList()
            candidates.clear()
            result
        } else {
            assert(false)
            listOf()
        }
        return Pair(ResolvedName(candidate.symbol, address, candidate.dependencies), removed)
    }

    fun isResolvable(address: UInt, resolvedNames: Map<String, ResolvedName>): Boolean {
        val candidate = candidates[address] ?: return false
        if (candidate.symbol.size >= 16u) return true
        // For small symbols, require that all dependencies are known and match.
        for ((name, dependencyAddress) in candidate.dependencies) {
            val resolvedAddress = resolvedNames[name]?.address ?: return false
            if (resolvedAddress != dependencyAddress) return false
        }
        return true
    }
}

enum class ResolvingStatus {
    RESOLVED, UNRESOLVED, DROPPED,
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

    /*
    fun resolve(unresolvedSymbol: UnresolvedSymbol): ResolvedName {
        assert(unresolvedSymbol in symbols)
        return unresolvedSymbol.resolve(address)
    }
    */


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

    fun isResolvable(resolvedNames: Map<String, ResolvedName>): Boolean {
        if (status() != ResolvingStatus.RESOLVED) return false
        return symbols.first().isResolvable(address, resolvedNames)
    }
}

class ResolvedSymbol(val name: String, val address: UInt) {
    var symbol: Symbol? = null
    var dependencies = mapOf<String, UInt>()

    constructor(symbol: Symbol, address: UInt, dependencies: Map<String, UInt>) : this(symbol.name, address) {
        this.symbol = symbol
        this.dependencies = dependencies
    }
}

class ResolvedName(val name: String) {
    val symbols = mutableMapOf<UInt, ResolvedSymbol>()

    constructor(symbol: Symbol, address: UInt, dependencies: Map<String, UInt>) : this(symbol.name) {
        symbols[address] = ResolvedSymbol(symbol, address, dependencies)
    }

    constructor(name: String, address: UInt) : this(name) {
        symbols[address] = ResolvedSymbol(name, address)
    }

    fun isAmbiguous(): Boolean = symbols.count() > 1
}

class Resolved

data class Interval(val a: UInt, val b: UInt) {
    val start = minOf(a, b)
    val end = maxOf(a, b)
    val length get() = end - start

    fun extend(value: UInt): Interval = Interval(minOf(start, value), maxOf(end, value))
    fun merge(interval: Interval): Interval = Interval(minOf(start, interval.start), maxOf(end, interval.end))
    fun contains(value: UInt): Boolean = value >= start && value < end
    fun overlap(interval: Interval): Boolean = start <= interval.end && interval.start <= end
}

class AddressInfo(val address: UInt) {
    var isResolved: Boolean = false
    val symbols = mutableListOf<Symbol>()
}

class AddressMap(val start: UInt) {
    val addresses = mutableListOf<AddressInfo>()

    fun getAddressInfo(address: UInt): AddressInfo {
        return addresses[((address - start) / 4u).toInt()]
    }

    fun isResolved(address: UInt): Boolean = getAddressInfo(address).isResolved
    fun isNotResolved(address: UInt): Boolean = !getAddressInfo(address).isResolved

    fun addCandidate(address: UInt, symbol: Symbol) {
        val start = (address - this.start).toInt() / 4
        val end = (address + symbol.size - this.start).toInt() / 4
        for (i in start..<end) {
            addresses[i].symbols.add(symbol)
        }
    }

    fun resolve(address: UInt, symbol: Symbol) {
        var info = getAddressInfo(address)
        assert(!info.isResolved)
        assert(info.symbols.contains(symbol))

        info.symbols.clear()
        info.symbols.add(symbol)
    }
}

class SymbolMap {
    val resolved = mutableMapOf<Pair<String, UInt>, Symbol>()
    val unresolved = mutableMapOf<Pair<String, UInt>, Symbol>()

    fun get(name: String, address: UInt): Symbol {}
}

class SymbolScanner(private val symbolDB: SymbolDatabase) {
    private val unresolvedAddresses = mutableMapOf<UInt, UnresolvedAddress>()
    private val unresolvedSymbols = mutableMapOf<String, UnresolvedSymbol>()
    private val leftOverSymbols = mutableMapOf<UInt, List<Symbol>>()
    private val dependentAddresses = mutableMapOf<String, MutableSet<UInt>>()

    private val resolvedNames = mutableMapOf<String, ResolvedName>()
    private val ambiguousAddresses = mutableMapOf<UInt, MutableList<Symbol>>()
    private val newlyResolved = ArrayDeque<ResolvedName>()

    fun getResolvedNames(): Map<String, ResolvedName> = resolvedNames
    fun getAmbiguousAddresses(): Map<UInt, List<Symbol>> = ambiguousAddresses

    fun scan(memory: ProgramMemory) {
        scanCandidates(memory)

        resolveUnambiguousAddresses()
        while (newlyResolved.isNotEmpty()) {
            println("%d newly resolved names".format(newlyResolved.count()))
            val symbols = newlyResolved.toList()
            newlyResolved.clear()

            // Update which addresses a library covers from the newly resolved names.
            updateLibraryRegions(symbols)
            // Use the now-known addresses of the newly resolved names' called functions to resolve more names.
            resolveDependencies(symbols)

            // Remove candidates whose called function addresses do not match already resolved addresses.
            disambiguateDependents(symbols)
            // Remove candidates that do not fall within its library's region.
            disambiguateByLibrary()
            combineAmbiguous()
            resolveUnambiguousAddresses()
        }

        for ((address, unresolvedAddress) in unresolvedAddresses) {
            for (symbol in unresolvedAddress.symbols) {
                if (symbol.isResolvable(address, resolvedNames)) {
                    ambiguousAddresses.getOrPut(address) { mutableListOf() }.add(symbol.getCandidateSymbol(address)!!)
                }
            }
        }

        println(
            "%d unresolved names and %d unresolved addresses left".format(
                unresolvedSymbols.count(), unresolvedAddresses.count()
            )
        )
        for ((address, unresolved) in unresolvedAddresses) {
            println(
                "%06X: %s (%s)".format(
                    address.toLong(),
                    unresolved.symbols.joinToString { v -> v.name },
                    unresolved.status()
                )
            )
        }
        for ((name, unresolved) in unresolvedSymbols) {
            println("%s: %s".format(name, unresolved.getCandidateAddresses().joinToString { v -> v.toHexString() }))
        }
        for ((library, region) in libraryRegions) {
            println("%s: %06X - %06X".format(library, region.start.toLong(), region.end.toLong()))
        }
    }

    private fun resolveUnambiguousAddresses() {
        val toResolve = unresolvedAddresses.values.filter { it.status() != ResolvingStatus.UNRESOLVED }.toList()
        for (address in toResolve) {
            //println("%06X".format(address.address.toLong()))
            if (address.isResolvable(resolvedNames)) {
                println("resolving now-unambiguous %06X".format(address.address.toLong()))
                resolveAddress(address.address)
            } else if (address.status() == ResolvingStatus.DROPPED) {
                println("dropping now-unambiguous %06X".format(address.address.toLong()))
                unresolvedAddresses.remove(address.address)
            }
        }
    }

    /**
     * Update which addresses a library covers from the newly resolved names.
     */
    private fun updateLibraryRegions(names: List<ResolvedName>) {
        for (resolved in names) {
            val symbol = resolved.symbol ?: continue
            val library = symbol.library
            val symbolInterval = Interval(resolved.address, resolved.address + symbol.size)
            if (library in libraryRegions) {
                libraryRegions[library] = libraryRegions[library]!!.merge(symbolInterval)
            } else {
                libraryRegions[library] = symbolInterval
            }
        }
    }

    /**
     * Once a name is resolved, we know the addresses of all its called functions---resolve these.
     */
    private fun resolveDependencies(symbols: List<ResolvedName>) {
        for (resolved in symbols) {
            if (resolved.symbol == null) {
                println("%s not in database".format(resolved.name))
                // The resolved name has no associated symbol in the database
                // (it's likely an unknown variant of the symbol).
                continue
            }

            val dependencies = resolved.dependencies
            println(
                "Dependencies of %s: %s".format(
                    resolved.name,
                    dependencies.values.joinToString(", ") { v -> v.toHexString() })
            )
            for ((name, address) in dependencies) {
                resolveName(name, address) ?: continue
            }
        }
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
            "  %06X: %s (mismatches %s)".format(address.address.toLong(),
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
                        adjacency.before, libraryRegions[adjacency.before]!!.end.toLong()
                    )
                )
            }
            if (adjacency.after != null) {
                println(
                    "  library %s (starting at %06X)".format(
                        adjacency.after, libraryRegions[adjacency.after]!!.start.toLong()
                    )
                )
            }
        }
    }

    private fun combineAmbiguous() {/*
        val byHash = mutableMapOf<String, UnresolvedAddress>()
        for ((_, unresolved) in unresolvedAddresses) {

        }
        */
    }

    private fun resolveAddressForLibrary(address: UInt, library: String) {
        val unresolvedAddress = unresolvedAddresses[address] ?: return
        val candidates = unresolvedAddress.getCandidatesFromLibrary(library)
        if (candidates.count() == 1) {
            println(
                "resolving %06X with symbol %s in library %s".format(
                    address.toLong(), candidates.first().name, library
                )
            )
            resolve(candidates.first(), unresolvedAddress)
        } else {
            println(
                "ambiguous library resolution: %s (%s)".format(
                    candidates.joinToString { it.name }.toString(), library
                )
            )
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
            if (address in leftOverSymbols) {
                val candidates = symbolDB.find(name).intersect(leftOverSymbols[address]!!)
                if (candidates.count() > 1) {
                    println("  ambiguous with same name")
                } else if (candidates.count() == 1) {
                    return resolveSymbol(candidates.first(), address)
                }
            }
            println("  name not in database")
            resolve(name, address)
        }
    }

    //******************************************************************************************************************
    // Resolving UnresolvedAddresses

    /**
     * Resolves an UnresolvedAddress if it only has a single candidate.
     */
    private fun resolveAddress(address: UInt) {
        val unresolvedAddress = unresolvedAddresses[address] ?: return
        assert(unresolvedAddress.status() == ResolvingStatus.RESOLVED)
        println("%06X: %d (%s)".format(address.toLong(), unresolvedAddress.symbols.count(), unresolvedAddress.status()))
        resolve(unresolvedAddress.symbols.first(), unresolvedAddress)
    }

    //******************************************************************************************************************
    // Resolving UnresolvedSymbols

    /**
     * Marks a name resolved with an associated Symbol.
     */
    private fun resolveSymbol(symbol: Symbol, address: UInt): ResolvedName {
        val resolved = ResolvedName(symbol, address, mapOf())
        markResolved(resolved)
        return resolved
    }

    /**
     * Resolves an UnresolvedName given an address; this is not necessarily one of its candidates.
     */
    private fun resolveSymbol(unresolved: UnresolvedSymbol, address: UInt): ResolvedName {
        if (unresolved.hasCandidateAt(address)) {
            println("  address is already a candidate for the name")
            return resolve(unresolved, unresolvedAddresses[address]!!)
        }

        println(
            "  address is NOT already a candidate for the name (%s)".format(
                unresolved.getCandidateAddresses().joinToString { v -> v.toHexString() })
        )
        // Cannot associate a symbol definition, and also cannot remove it from the candidates because it's not
        // there in the first place.
        return resolve(unresolved, address)
    }

    //******************************************************************************************************************
    // Primitives for resolving

    /**
     * Resolve a name in case both the UnresolvedAddress and UnresolvedAddress are known.
     */
    private fun resolve(
        unresolvedName: UnresolvedSymbol, unresolvedAddress: UnresolvedAddress
    ): ResolvedName {
        assert(unresolvedName.hasCandidateAt(unresolvedAddress.address))
        println("Resolved name %s at address %06X".format(unresolvedName.name, unresolvedAddress.address.toLong()))
        val (resolved, removedCandidates) = unresolvedName.resolve(unresolvedAddress.address)
        if (unresolvedName.hasNoCandidates()) {
            unresolvedSymbols.remove(unresolvedName.name)
        }
        // Remove any candidates that were removed from the UnresolvedSymbol also from their associated addresses.
        for (candidate in removedCandidates) {
            val address = unresolvedAddresses[candidate] ?: continue
            address.removeCandidate(unresolvedName)
        }
        markResolved(resolved)
        return resolved
    }

    private fun resolve(unresolvedName: UnresolvedSymbol, address: UInt): ResolvedName {
        assert(unresolvedName.hasNoCandidateAt(address))
        return resolve(unresolvedName.name, address)
    }

    private fun resolve(name: String, address: UInt): ResolvedName {
        val resolved = ResolvedName(name, address)
        markResolved(resolved)
        return resolved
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

    //******************************************************************************************************************

    /**
     * Scan over the given [ProgramMemory] for [Symbol]s whose hash matches at an address.
     */
    private fun scanCandidates(memory: ProgramMemory) {
        var offset = 0u
        while (offset < memory.size()) {
            val scannedSymbols = symbolDB.scan(memory, offset)
            val symbols = scannedSymbols.filter { it.size >= 12u }.toList()
            val leftOver = scannedSymbols.filter { it.size < 12u }.toList()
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
            }
            if (leftOver.isNotEmpty()) {
                leftOverSymbols[memory.toAddress(offset)] = leftOver
            }
            offset += 4u
        }
    }
}