package dev.losttemplar.symboldb

class DependencyFilter(private val symbolMap: SymbolMap) {
    val incomplete = mutableSetOf<SymbolInstance>()
    val complete = mutableSetOf<SymbolInstance>()
    val removed = mutableSetOf<SymbolInstance>()
    private val inflight = mutableSetOf<SymbolInstance>()

    fun filter(instances: Collection<SymbolInstance>) {
        reset()
        filterIncompleteDependencyChains(instances)
        filterLocalOnlyLibraries(instances)
    }

    private fun reset() {
        incomplete.clear()
        complete.clear()
        removed.clear()
        inflight.clear()
    }

    private fun filterIncompleteDependencyChains(instances: Collection<SymbolInstance>) {
        for (instance in instances) {
            if (removed.contains(instance) || incomplete.contains(instance) || complete.contains(instance) || instance.dependencies.isEmpty()) continue
            inflight.clear()
            filter(instance, 0)
        }
    }

    private fun filterLocalOnlyLibraries(instances: Collection<SymbolInstance>) {
        for (library in symbolMap.getLibraries()) {
            val inLibrary = symbolMap.getByLibrary(library)
            val globalCount = inLibrary.count { it.symbol.scope != SymbolScope.LOCAL }
            if (globalCount == 0) {
                inLibrary.forEach { removed.add(it) }
            }
        }
    }

    private fun filter(instance: SymbolInstance, depth: Int): Boolean {
        if (inflight.contains(instance)) {
            logger.trace { "%s└─recursion detected: %s ✔".format("│ ".repeat(depth), instance) }
            // Assume completeness because
            //  a) the dependency exists (it's recursion after all)
            //  b) if the call chain is incomplete somewhere, it will still get found out
            return false
        }
        inflight.add(instance)
        logger.trace { "%schecking %s".format("│ ".repeat(depth), instance) }
        var isIncomplete = false
        for ((name, dependency) in instance.dependencies) {
            if (dependency.isExternal) {
                logger.trace {
                    "%s%s[%07X] (external) ✔".format(
                        "│ ".repeat(depth + 1),
                        name,
                        dependency.address.toLong()
                    )
                }
                continue
            }

            val instances = symbolMap.getInstances(name, dependency.address)
            if (dependency.isLocal) {
                for (i in instances) {
                    if (i.symbol.library != instance.symbol.library) {
                        removed.add(i)
                    }
                }
            }
            val candidates = eliminateIdenticals(instances)
            if (candidates.isEmpty()) {
                logger.trace {
                    "%s│ dependency %s@%07X not found ✘".format(
                        "│ ".repeat(depth), name, dependency.address.toLong()
                    )
                }
                isIncomplete = true
            }

            val matches = mutableListOf<SymbolInstance>()
            for (candidate in candidates) {
                if (!filter(candidate, depth + 1)) {
                    matches.add(candidate)
                }
            }
            if (matches.isEmpty()) {
                isIncomplete = true
            } else if (matches.count() > 1) {
                if (logger.isTraceEnabled()) {
                    for (match in matches) {
                        logger.trace { "More than one dependency matches:" }
                        logger.trace {
                            "  - %s ; %s".format(match,
                                match.dependencies.entries.toList()
                                    .joinToString { "%s:%07X\n".format(it.key, it.value.address.toLong()) })
                        }
                    }
                }
            }
        }
        if (isIncomplete) {
            logger.trace { "%s└─▶ %s ✘".format("│ ".repeat(depth), instance) }
            incomplete.add(instance)
        } else {
            logger.trace { "%s└─▶ %s ✔".format("│ ".repeat(depth), instance) }
            complete.add(instance)
        }
        inflight.remove(instance)
        return isIncomplete
    }

    private data class SymbolUniqueness(
        val name: String, val hash: String, val dependencies: Map<String, SymbolDependency>, val size: UInt
    )

    private fun eliminateIdenticals(candidates: Collection<SymbolInstance>): List<SymbolInstance> {
        return candidates.distinctBy {
            SymbolUniqueness(
                it.symbol.name, it.symbol.hash.toHexString(), it.dependencies, it.symbol.size
            )
        }
    }
}
