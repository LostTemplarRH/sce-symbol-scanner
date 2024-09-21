package dev.losttemplar.gdtbuilder.types

internal class TopologicalSorter(declarations: Collection<TypeDeclaration>) {
    private class Node(
        val declaration: TypeDeclaration,
    ) {
        val definePredecessors = mutableSetOf<Node>()
        val defineSuccessors = mutableSetOf<Node>()
        val declarePredecessors = mutableSetOf<Node>()
        val declareSuccessors = mutableSetOf<Node>()

        fun hasNoPredecessors(): Boolean = declarePredecessors.isEmpty() && definePredecessors.isEmpty()
    }

    private val nodes = mutableMapOf<TypeDeclaration, Node>()
    private val noPredecessors = mutableSetOf<Node>()
    private val onlyDeclarePredecessors = mutableSetOf<Node>()

    init {
        buildGraph(declarations)
    }

    private fun buildGraph(declarations: Collection<TypeDeclaration>) {
        for (declaration in declarations) {
            val node = nodes.getOrPut(declaration) { Node(declaration) }
            val dependencies = declaration.type.getDependencies()
            var declareCount = 0u
            var defineCount = 0u
            for (dependency in dependencies) {
                val dependencyNode = nodes.getOrPut(dependency.declaration) { Node(dependency.declaration) }
                if (dependency.kind == DependencyKind.MustBeDefined) {
                    node.definePredecessors.add(dependencyNode)
                    dependencyNode.defineSuccessors.add(node)
                    defineCount += 1u
                } else {
                    node.declarePredecessors.add(dependencyNode)
                    dependencyNode.declareSuccessors.add(node)
                    declareCount += 1u
                }
            }
            if (declareCount + defineCount == 0u) {
                noPredecessors.add(node)
            } else if (defineCount == 0u) {
                onlyDeclarePredecessors.add(node)
            }
        }
    }

    fun sort(consumer: DeclarationConsumer) {
        while (noPredecessors.isNotEmpty() || onlyDeclarePredecessors.isNotEmpty()) {
            while (noPredecessors.isNotEmpty()) {
                val node = noPredecessors.last()
                noPredecessors.remove(node)
                for (successor in node.defineSuccessors) {
                    successor.definePredecessors.remove(node)
                    if (successor.definePredecessors.isEmpty() && successor.declarePredecessors.isEmpty()) {
                        noPredecessors.add(successor)
                        onlyDeclarePredecessors.remove(successor)
                    } else if (successor.defineSuccessors.isEmpty()) {
                        onlyDeclarePredecessors.add(successor)
                    }
                }
                for (successor in node.declareSuccessors) {
                    successor.declarePredecessors.remove(node)
                    if (successor.hasNoPredecessors()) {
                        noPredecessors.add(successor)
                        onlyDeclarePredecessors.remove(successor)
                    } else if (successor.definePredecessors.isEmpty()) {
                        onlyDeclarePredecessors.add(successor)
                    }
                }
                define(node, consumer)
            }

            while (onlyDeclarePredecessors.isNotEmpty()) {
                val node = onlyDeclarePredecessors.last()
                onlyDeclarePredecessors.remove(node)
                var cyclic = false
                for (predecessor in node.declarePredecessors) {
                    forwardDeclare(predecessor, consumer)
                    cyclic = cyclic || predecessor == node
                    for (successor in predecessor.declareSuccessors) {
                        if (successor == node) continue
                        successor.declarePredecessors.remove(predecessor)
                        if (successor.hasNoPredecessors()) {
                            onlyDeclarePredecessors.remove(successor)
                            noPredecessors.add(successor)
                        }
                    }
                    predecessor.declareSuccessors.clear()
                }
                node.declarePredecessors.clear()
                noPredecessors.add(node)
            }
        }
    }

    private fun forwardDeclare(node: Node, consumer: DeclarationConsumer) {
        consumer.declare(node.declaration)
    }

    private fun define(node: Node, consumer: DeclarationConsumer) {
        consumer.define(node.declaration)
    }
}

