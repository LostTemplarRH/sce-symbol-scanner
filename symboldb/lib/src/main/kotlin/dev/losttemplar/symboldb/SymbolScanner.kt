package dev.losttemplar.symboldb

import io.github.oshai.kotlinlogging.KotlinLogging

val logger = KotlinLogging.logger {}

data class ResolvedSymbol(val symbol: Symbol, val actualSize: UInt)
data class UnresolvedSymbol(val symbol: Symbol, val actualSize: UInt)
data class UnknownSymbol(val name: String, val actualSize: UInt)

data class ScanResult(
    val resolved: Map<UInt, List<ResolvedSymbol>>,
    val unresolved: Map<UInt, List<UnresolvedSymbol>>,
    val unknownVariants: Map<UInt, UnknownSymbol>
)

class SymbolScanner(private val symbolDB: SymbolDatabase) {
    private var symbolMap = SymbolMap(listOf())
    private var candidateTracker = CandidateTracker()
    private val equivalenceTracker = EquivalenceTracker()
    private val unknownVariants = mutableMapOf<UInt, UnknownSymbol>()

    fun scan(memory: ProgramMemory, libraryVersions: Map<String, Version>): ScanResult {
        logger.info { "DEBUG: ${logger.isDebugEnabled()}, TRACE: ${logger.isTraceEnabled()}" }

        logger.info {
            "Start scanning addresses ${memory.getStart().toString(16)} - ${
                memory.getEnd().toString(16)
            } (${memory.size().toString(16)} bytes)"
        }
        if (logger.isDebugEnabled()) {
            for ((library, version) in libraryVersions) {
                logger.debug { "$library: $version" }
            }
        }

        scanCandidates(memory, libraryVersions)

        while (candidateTracker.hasCandidates()) {
            while (candidateTracker.hasResolveCandidates()) {
                logger.debug {
                    "-- %d left --%s".format(
                        candidateTracker.countResolveCandidates().toLong(), "-".repeat(50)
                    )
                }
                val candidate = candidateTracker.getNextResolveCandidate()
                logger.debug { "Try to resolve $candidate" }
                if (candidate.symbol.staticSize() >= 32u * 8u) {
                    resolveCandidate(candidate)
                }
            }

            while (candidateTracker.hasDisambiguateCandidates()) {
                val candidate = candidateTracker.getNextDisambiguateCandidate()
                logger.debug { "Try to disambiguate %07X".format(candidate.toLong()) }
                candidateTracker.getCandidates(candidate).forEach { logger.debug { "    - $it" } }
                disambiguate(candidate)
            }
        }

        val result = buildResult()
        logResults(result)
        return result
    }

    private fun logResults(result: ScanResult) {
        if (logger.isTraceEnabled()) {
            val grouper = ScanResultGrouper()
            val tree = grouper.group(result)
            val lines = tree.toLines()
            for (line in lines) {
                val groupLine = when (line.groupPosition) {
                    TreePosition.First -> "┌─"
                    TreePosition.Last -> "└─"
                    TreePosition.Middle -> "├─"
                    TreePosition.Only -> "──"
                }
                val connector = if (line.groupPosition == TreePosition.Last) "  " else "│ "
                val symbolLine = when (line.entryPosition) {
                    TreePosition.First -> "$groupLine┬─"
                    TreePosition.Last -> "$connector└─"
                    TreePosition.Middle -> "$connector├─"
                    TreePosition.Only -> "$groupLine──"
                }

                val start = line.address.toString(16).padStart(8, '0')
                val end = (line.address + line.symbol.actualSize).toString(16).padStart(8, '0')
                logger.trace { "$symbolLine $start-$end ${line.symbol.symbol.name} (${line.symbol.symbol.library})" }
            }

            /*
            val resolved = result.resolved.flatMap { (key, values) -> values.map { value -> key to value } }
            val sortedList = resolved.sortedBy { it.first }
            for ((address, symbol) in sortedList) {
                logger.trace {
                    "%08X,%s,%d,%s,%s,%08x".format(
                        address.toLong(),
                        symbol.symbol.name,
                        symbol.symbol.size.toLong(),
                        symbol.symbol.library,
                        symbol.symbol.hash.toHexString(),
                        symbol.symbol.variantHash.toLong()
                    )
                }
            }
            */
        }
    }

    private fun resolveCandidate(candidate: SymbolInstance) {
        resolve(candidate, ResolutionStatusReason.ConfidentMatch)

        val toResolveNeighbors = mutableListOf(candidate)
        while (toResolveNeighbors.isNotEmpty()) {
            val instance = toResolveNeighbors.last()
            toResolveNeighbors.removeLast()
            toResolveNeighbors.addAll(resolveDependencies(instance))
            val neighbors = resolveNeighbors(instance)
            for (neighbor in neighbors) {
                toResolveNeighbors.addAll(resolveDependencies(neighbor))
            }
        }
    }

    private fun resolveNeighbors(candidate: SymbolInstance): List<SymbolInstance> {
        return resolvePredecessors(candidate) + resolveSuccessors(candidate)
    }

    private fun resolveDependencies(instance: SymbolInstance): List<SymbolInstance> {
        logger.debug { "Try resolving dependencies of %s...".format(instance) }
        val resolved = mutableListOf<SymbolInstance>()
        for ((name, dependency) in instance.dependencies) {
            if (dependency.isExternal) {
                resolveExternal(name, dependency.address)
                continue
            }

            logger.debug {
                "  ...try resolving dependency %s @ %06X".format(
                    name, dependency.address.toLong()
                )
            }
            val instances = symbolMap.getInstances(name, dependency.address).filter { it.isNotDiscarded }
            if (instances.count() == 1) {
                if (!instances.first().isResolved) {
                    resolved.add(instances.first())
                    resolve(instances.first(), ResolutionStatusReason.CallerResolved)
                } else {
                    logger.debug { "  -> already resolved" }
                }
                //resolve(instances.first(), ResolutionStatusReason.CallerResolved)
            } else if (instances.isEmpty()) {
                resolveUnknown(name, dependency.address)
            } else {
                logger.debug { "      ignoring because more than one dependency of $instance matches:" }
                instances.forEach { logger.debug { "      - $it" } }
                //throw AssertionError("ambiguous dependence; should not happen")
            }
        }
        return resolved
    }

    private fun resolveSuccessors(instance: SymbolInstance): List<SymbolInstance> {
        var current: SymbolInstance? = instance
        val resolved = mutableListOf<SymbolInstance>()
        while (current != null) {
            val (isMatch, next) = resolveSuccessor(current)
            current = next
            if (isMatch) resolved.add(current!!)
        }
        return resolved
    }

    private fun resolvePredecessors(instance: SymbolInstance): List<SymbolInstance> {
        var current: SymbolInstance? = instance
        val resolved = mutableListOf<SymbolInstance>()
        while (current != null) {
            val (isMatch, next) = resolvePredecessor(current)
            current = next
            if (isMatch) resolved.add(current!!)
        }
        return resolved
    }

    private fun resolveSuccessor(instance: SymbolInstance): Pair<Boolean, SymbolInstance?> {
        logger.debug { "Try resolving successor @ %08X".format(instance.end.toLong()) }
        val candidates =
            candidateTracker.getSuccessors(instance).filter { it.symbol.library == instance.symbol.library }
        return resolveNeighbor(candidates)
    }

    private fun resolveNeighbor(candidates: Collection<SymbolInstance>): Pair<Boolean, SymbolInstance?> {
        if (candidates.count() == 1) {
            val candidate = candidates.first()
            logger.debug { "  -> ✔ $candidate" }
            resolve(candidate, ResolutionStatusReason.AdjacentLibrary)
            return Pair(true, candidate)
        } else if (candidates.isEmpty()) {
            logger.debug { "  -> ✘ no candidates" }
            return Pair(false, null)
        } else if (areEquivalent(candidates)) {
            // Don't resolve, but continue scanning neighbors
            logger.debug { "  -> ▼ continuing, but not resolving because equivalent:" }
            candidates.forEach { logger.debug { "  - $it" } }
            candidateTracker.weaklyResolve(candidates)
            return Pair(false, candidates.first())
        } else {
            logger.debug { "  -> ✘ multiple candidates: %s".format(candidates.joinToString(", ") { it.symbol.toString() }) }
            return Pair(false, null)
        }
    }

    private fun areEquivalent(candidates: Collection<SymbolInstance>): Boolean {
        if (candidates.isEmpty()) return true
        val firstValue = candidates.first().equivalence()
        return candidates.all { it.equivalence() == firstValue }
    }

    private fun resolvePredecessor(instance: SymbolInstance): Pair<Boolean, SymbolInstance?> {
        logger.debug { "Try resolving predecessor ending @ %08X".format(instance.start.toLong()) }
        val candidates =
            candidateTracker.getPredecessors(instance).filter { it.symbol.library == instance.symbol.library }
        return resolveNeighbor(candidates)
    }

    private fun disambiguate(address: UInt): Boolean {
        //logger.debug { "    ...try disambiguating by dependencies" }
        //return disambiguateByDependencies(address)
        return false
    }

    private fun disambiguateByDependencies(address: UInt): Boolean {
        val instances = candidateTracker.getCandidates(address)
        var determined = true
        var match: SymbolInstance? = null
        for (instance in instances) {
            if (hasDependenciesSatisfied(instance)) {
                if (match != null) {
                    determined = false
                    break
                }
                match = instance
            }
        }
        if (determined && match != null) {
            candidateTracker.retain(match, ResolutionStatusReason.InconsistentPairing)
            logger.debug { "    -> ✔ resolved ambiguity to $match" }
            return true
        }

        logger.debug { "    -> ✘ still ambiguous" }
        return false
    }

    private fun hasDependenciesSatisfied(instance: SymbolInstance): Boolean {
        if (instance.dependencies.count() < 2) return false
        for ((name, dependence) in instance.dependencies) {
            if (dependence.isExternal) continue
            val candidates = symbolMap.getInstances(name, dependence.address)
            if (candidates.isEmpty()) return false
        }
        return true
    }

    private fun buildResult(): ScanResult {
        val resolvedInstances = candidateTracker.getByStatus(ResolutionStatus.RESOLVED).toMutableSet()
        //equivalenceTracker.unfilter(resolvedInstances)
        for (address in candidateTracker.getWeaklyResolved()) {
            resolvedInstances.addAll(candidateTracker.getCandidates(address))
        }
        val resolved = resolvedInstances.groupBy { it.address }
            .mapValues { it.value.map { instance -> ResolvedSymbol(instance.symbol, instance.actualSize) } }.toMap()

        val unresolved = candidateTracker.getByStatus(ResolutionStatus.UNRESOLVED).groupBy { it.address }
            .mapValues { it.value.map { instance -> UnresolvedSymbol(instance.symbol, instance.actualSize) } }.toMap()
        return ScanResult(resolved, unresolved, unknownVariants)
    }

    private fun resolve(instance: SymbolInstance, reason: ResolutionStatusReason) {
        if (instance.isResolved) {
            logger.debug { "    ...already resolved.".format(instance.address.toLong()) }
            return
        }
        candidateTracker.resolve(instance, reason)
        removeVariants(instance)
        removeDependentConflicts(instance)
        logger.debug { "    ✔ $instance" }
    }

    private fun resolveUnknown(name: String, address: UInt) {
    }

    private fun resolveExternal(name: String, address: UInt) {
    }

    private fun removeVariants(instance: SymbolInstance) {
        // Global means only one symbol with this name should appear in the entire executable.
        if (instance.shouldBeUnique()) {
            val variants = symbolMap.getVariants(instance)
            logger.trace { "    ...remove variants (%s)".format(variants.joinToString(", ") { it.toString() }) }
            for (variant in variants) {
                remove(variant, ResolutionStatusReason.OtherVariantResolved)
            }
        }
    }

    private fun removeDependentConflicts(instance: SymbolInstance) {
        logger.debug { "    ...checking reverse dependents of $instance" }

        val dependents = symbolMap.getDependents(instance).groupBy { it.address }.toMap()
        for ((address, symbols) in dependents) {
            logger.trace {
                "      - checking %07X: %s".format(
                    address.toLong(), symbols.joinToString(", ") { it.symbol.toString() })
            }
            val toRemove = candidateTracker.getCandidates(address).filter { !symbols.contains(it) }
            if (toRemove.isNotEmpty()) {
                removeAll(toRemove, ResolutionStatusReason.InconsistentPairing)
            }
        }
    }

    private fun remove(instance: SymbolInstance, reason: ResolutionStatusReason) {
        logger.debug { "      ...removed %s because of %s".format(instance.toString(), reason.toString()) }
        candidateTracker.remove(instance, reason)
    }

    private fun removeAll(instances: Collection<SymbolInstance>, reason: ResolutionStatusReason) {
        if (logger.isDebugEnabled()) {
            logger.debug { "        removed multiple symbol instances because of $reason:" }
            instances.forEach { logger.debug { "          - removed $it" } }
        }
        candidateTracker.removeAll(instances, reason)
    }

    /**
     * Scan over the given [ProgramMemory] for [Symbol]s whose hash matches at an address.
     */
    private fun scanCandidates(memory: ProgramMemory, libraryVersions: Map<String, Version>) {
        val allInstances = mutableSetOf<SymbolInstance>()
        for (offset in 0u..<memory.size() step 4) {
            val address = memory.toAddress(offset)
            val symbols = symbolDB.scan(memory, offset).map { makeSymbolInstance(memory, address, it) }.filter {
                val viability = it.isViable(memory, libraryVersions)
                if (viability != SymbolViability.Viable) {
                    logger.trace { "Discarding $it; not viable because $viability" }
                    false
                }
                true
            }
            // remove prefixes (variants of a function with the same where one is exactly the beginning of the other)
            // TODO: this information is actually also given by the scanning tree...
            //val prefixesRemoved =
//                symbols.groupBy { Triple(it.name, it.library, it.dependencies) }
//                    .map { entry -> entry.value.maxByOrNull { it.size }!! }
            allInstances.addAll(symbols)
        }

        if (logger.isTraceEnabled()) {
            allInstances.forEach { logger.trace { "Considering $it" } }
        }

        symbolMap = SymbolMap(allInstances)
        val filter = DependencyFilter(symbolMap)
        filter.filter(allInstances)
        for (instance in filter.removed) {
            allInstances.remove(instance)
        }
        for (instance in filter.incomplete) {
            allInstances.remove(instance)
        }

        //val instances = equivalenceTracker.filter(allInstances)
        val instances = allInstances

        logger.debug { "Found %d symbol instances".format(instances.count()) }
        candidateTracker = CandidateTracker(instances)
        symbolMap = SymbolMap(instances)
    }

    private class EquivalenceTracker {
        private val equivalenceMap = mutableMapOf<SymbolInstance, Set<SymbolInstance>>()

        fun filter(instances: Collection<SymbolInstance>): List<SymbolInstance> {
            equivalenceMap.clear()

            val byEquivalence = mutableMapOf<SymbolInstanceEquivalence, MutableList<SymbolInstance>>()
            instances.forEach {
                byEquivalence.getOrPut(it.equivalence()) { mutableListOf() }.add(it)
            }

            val filteredInstances = mutableListOf<SymbolInstance>()
            for ((_, equivalentInstances) in byEquivalence) {
                val representative = equivalentInstances.first()
                filteredInstances.add(representative)
                representative.isRepresentative = true
                if (equivalentInstances.count() > 1) {
                    if (logger.isDebugEnabled()) {
                        logger.debug { "Found equivalent symbol instances @ %08X".format(representative.address.toLong()) }
                        logger.debug { "  $representative (representative)" }
                        equivalenceMap[representative] = equivalentInstances.filter { it != representative }.toSet()
                        equivalenceMap[representative]!!.forEach { if (it != representative) logger.debug { "  ≡ $it" } }
                    }
                }
            }

            return filteredInstances
        }

        fun unfilter(instances: MutableSet<SymbolInstance>) {
            for ((instance, equivalentInstances) in equivalenceMap) {
                if (instance in instances) {
                    logger.debug { "Adding back equivalent instances of $instance:" }
                    equivalentInstances.forEach { logger.debug { "  - $it" } }
                    instances.addAll(equivalentInstances)
                }
            }
        }
    }

    private fun makeSymbolInstance(memory: ProgramMemory, address: UInt, symbol: Symbol): SymbolInstance {
        val startOffset = memory.toOffset(address)
        val dependencies = symbol.resolveDependencies(memory, startOffset)
        var offset = startOffset + symbol.size
        while (offset < memory.size() && memory.readWord(offset) == 0u) offset += 4u
        return SymbolInstance(address, symbol, dependencies, offset - startOffset)
    }
}