package dev.losttemplar.symboldb

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNames
import kotlinx.serialization.json.decodeFromStream
import java.io.File
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.io.path.div

@Serializable
data class SymbolRelocation(val symbol: String, val type: RelocationType) {
    fun disabled(value: UInt): UInt {
        when (type) {
            RelocationType.NONE -> return value
            RelocationType.MIPS_26 -> return value and 0xfc000000u
            RelocationType.MIPS_LO16 -> return value and 0xffff0000u
            RelocationType.MIPS_HI16 -> return value and 0xffff0000u
            RelocationType.MIPS_32 -> return 0u
        }
    }
}

@Serializable
enum class SymbolType {
    @JsonNames("function")
    FUNCTION,

    @JsonNames("variable")
    VARIABLE,
}

@Serializable
data class JsonSymbol(
    val type: SymbolType,
    val size: UInt,
    val library: String,
    val versions: List<String>,
    val relocations: Map<UInt, SymbolRelocation>,
)

class Symbol(
    val type: SymbolType,
    val size: UInt,
    val name: String,
    val hash: ByteArray,
    val library: String,
    val relocations: Map<UInt, SymbolRelocation>,
) {
    @OptIn(ExperimentalStdlibApi::class)
    constructor(symbol: JsonSymbol, name: String, hash: String) : this(
        symbol.type,
        symbol.size,
        name,
        hash.hexToByteArray(),
        symbol.library,
        symbol.relocations
    )

    fun matches(memory: ProgramMemory, offset: UInt): Boolean {
        val digester = MessageDigest.getInstance("SHA-1")
        var bytes = memory.extract(offset, size)
        for ((relOffset, relocation) in relocations) {
            val disabled = relocation.disabled(bytes.getUIntAt(relOffset.toInt()))
            bytes.setUIntAt(relOffset.toInt(), disabled)
        }
        if (bytes.size < 16) {
            bytes += name.encodeToByteArray()
        }
        val digest = digester.digest(bytes)
        return digest.contentEquals(hash)
    }

    @OptIn(ExperimentalStdlibApi::class)
    override fun toString(): String {
        return "%s (%s)".format(name, hash.toHexString())
    }
}

@Serializable
enum class RelocationType(val valueName: String) {
    @JsonNames("none")
    NONE("NONE"),

    @JsonNames("mips_26")
    MIPS_26("MIPS_26"),

    @JsonNames("lo16")
    MIPS_LO16("MIPS_LO16"),

    @JsonNames("hi16")
    MIPS_HI16("MIPS_HI16"),

    @JsonNames("mips_32")
    MIPS_32("MIPS_32")
}

@Serializable
data class Relocation(val type: RelocationType, val symbol: String)

@Serializable
data class JsonMatch(val value: UInt, val relocation: Relocation? = null)

@Serializable
data class JsonNext(val match: JsonMatch, val child: JsonNode)

@Serializable
data class JsonNode(val skip: UInt, val offset: UInt, val next: Array<JsonNext>, val symbols: Map<String, String>)

class MatchEdge(var nodes: MutableList<MatchNode> = mutableListOf())

interface IMatches {
    fun description(): String
    fun getMatches(value: UInt): List<MatchNode>
    fun count(): UInt
    fun prettyPrint(indent: Int)
}

class MatchNode(
    val offset: UInt,
    val symbols: Map<String, String>,
    val next: List<IMatches> = listOf(),
) {
    fun prettyPrint(indent: Int) {
        println("MatchNode(%d)".format(offset.toLong()).prependIndent("  ".repeat(indent)))
        for ((symbol, hash) in symbols) {
            println("%s -> %s".format(symbol, hash).prependIndent("  ".repeat(indent + 1)))
        }
        for (e in next) {
            e.prettyPrint(indent + 2)
        }
    }

    fun getMatches(value: UInt): List<MatchNode> {
        val candidates = mutableListOf<MatchNode>()
        for (v in next) {
            val matches = v.getMatches(value)
            candidates += matches
        }
        return candidates
    }

    fun isLeaf(): Boolean {
        return next.isEmpty()
    }
}

class SymbolTree(private val root: MatchNode) {
    companion object {
        internal data class TraversalNode(val node: JsonNode, val visited: Boolean, val depth: Int)

        fun readDatabase(database: File): SymbolTree {
            val root = Json.decodeFromStream<JsonNode>(database.inputStream())
            val stack = ArrayDeque<TraversalNode>(listOf(TraversalNode(root, false, 0)))
            val postStack = ArrayDeque<MatchNode>()

            while (!stack.isEmpty()) {
                val traversal = stack.removeLast()
                if (traversal.visited) {
                    val node = traversal.node
                    val children = postStack.takeLast(node.next.count())
                    val next =
                        RelocationType.values()
                            .associateWith { mutableMapOf<UInt, MatchEdge>() }
                            .toMutableMap()
                    for ((i, child) in node.next.withIndex()) {
                        val relocationType = child.match.relocation?.type ?: RelocationType.NONE
                        val matches = next[relocationType]
                        println("Post: %s%d".format("  ".repeat(traversal.depth), child.match.value.toLong()))
                        if (matches != null) {
                            if (child.match.value in matches) {
                                matches[child.match.value]?.nodes?.add(children[i])
                            } else {
                                matches[child.match.value] =
                                    MatchEdge(mutableListOf<MatchNode>(children[i]))
                            }
                        }
                    }
                    val matches: List<IMatches> =
                        next.filter { it.value.isNotEmpty() }.map {
                            RelocationMatches(it.key, it.value)
                        }
                    postStack.subList(postStack.count() - node.next.count(), postStack.count()).clear()
                    postStack.addLast(MatchNode(node.offset, node.symbols, matches))
                } else {
                    if (traversal.node.next.isEmpty()) {
                        // leaf
                        postStack.addLast(MatchNode(traversal.node.offset, traversal.node.symbols))
                    } else {
                        stack.addLast(TraversalNode(traversal.node, true, traversal.depth))
                        for (child in traversal.node.next.reversed()) {
                            //println("Pre : %s%d".format("  ".repeat(traversal.depth), child.match.value.toLong()))
                            stack.addLast(TraversalNode(child.child, false, traversal.depth + 1))
                        }
                    }
                }
            }
            assert(postStack.count() == 1)
            postStack[0].prettyPrint(0)
            return SymbolTree(postStack[0])
        }
    }

    fun findMatches(memory: ProgramMemory, offset: UInt): Map<String, String> {
        val stack = ArrayDeque(listOf(root))
        val symbols = mutableMapOf<String, String>()
        while (stack.isNotEmpty()) {
            val node = stack.removeLast()
            val value = memory.readWord(offset + node.offset)
            val matches = node.getMatches(value)
            println(
                "%06X+%04X: %08X -> %d matches".format(
                    offset.toLong(),
                    node.offset.toLong(),
                    value.toLong(),
                    matches.count()
                )
            )
            for (match in matches) {
                if (match.isLeaf()) {
                    symbols.putAll(match.symbols)
                } else {
                    println(match.offset)
                    stack.add(match)
                }
            }
        }
        return symbols
    }
}

fun makeMask(relocationType: RelocationType): UInt {
    when (relocationType) {
        RelocationType.NONE -> return 0xffffffffu
        RelocationType.MIPS_26 -> return 0xfc000000u
        RelocationType.MIPS_LO16 -> return 0xffff0000u
        RelocationType.MIPS_HI16 -> return 0xffff0000u
        RelocationType.MIPS_32 -> return 0u
    }
}

class RelocationMatches(
    val relocationType: RelocationType,
    private val matches: Map<UInt, MatchEdge>,
) : IMatches {
    private val mask = makeMask(relocationType)

    override fun description(): String {
        return relocationType.toString()
    }

    override fun getMatches(value: UInt): List<MatchNode> {
        val masked = value and mask
        val match = matches[masked]
        return match?.nodes ?: listOf()
    }

    override fun count(): UInt {
        return matches.count().toUInt()
    }

    override fun prettyPrint(indent: Int) {
        println(
            "RelocationMatches(%s)"
                .format(relocationType.toString())
                .prependIndent("  ".repeat(indent))
        )
        for ((value, e) in matches) {
            println("%d:".format(value.toLong()).prependIndent("  ".repeat(indent + 1)))
            for (v in e.nodes) {
                v.prettyPrint(indent + 2)
            }
        }
    }
}

class SymbolDatabase(private val database: Path) {
    private val symbols: Map<Pair<String, String>, Symbol>
    private val tree: SymbolTree

    init {
        val symbolsJson = (database / "symbols.json").toFile()
        val jsonSymbols = Json.decodeFromStream<Map<String, Map<String, JsonSymbol>>>(symbolsJson.inputStream())
        val symbols = mutableMapOf<Pair<String, String>, Symbol>()
        for ((name, hashes) in jsonSymbols) {
            for ((hash, symbol) in hashes) {
                val newSymbol = Symbol(symbol, name, hash)
                symbols[Pair(name, hash)] = newSymbol
            }
        }
        this.symbols = symbols

        val treeJson = (database / "tree.json").toFile()
        this.tree = SymbolTree.readDatabase(treeJson)

    }

    fun scan(memory: ProgramMemory, offset: UInt): List<Symbol> {
        val candidates = tree.findMatches(memory, offset)
        val symbolList = mutableListOf<Symbol>()
        for ((name, hash) in candidates) {
            val symbol = find(name, hash) ?: continue
            if (symbol.matches(memory, offset)) {
                symbolList.add(symbol)
            }
        }
        return symbolList
    }

    fun find(name: String, hash: String): Symbol? {
        return symbols[Pair(name, hash)]
    }
}
