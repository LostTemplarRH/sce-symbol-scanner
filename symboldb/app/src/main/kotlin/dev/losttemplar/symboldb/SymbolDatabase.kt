package dev.losttemplar.symboldb

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNames
import kotlinx.serialization.json.decodeFromStream
import java.io.File
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.io.path.div

data class MaskedValue(var value: UInt = 0u, var mask: UInt = 0u) {
    fun apply(partial: MaskedValue): Boolean {
        val overlap = mask and partial.mask
        if ((value and overlap) != (partial.value and overlap)) {
            return false
        }
        value = value or partial.value
        mask = mask or partial.mask
        return true
    }

    fun isFullyDefined(): Boolean = mask == 0xffffffffu

    fun toUInt(): UInt? = if (isFullyDefined()) value else null
}

@Serializable
data class SymbolRelocation(val symbol: String, val type: RelocationType, val offset: UInt = 0u) {
    fun disabled(value: UInt): UInt {
        return when (type) {
            RelocationType.NONE -> value
            RelocationType.MIPS_26 -> value and 0xfc000000u
            RelocationType.MIPS_LO16 -> value and 0xffff0000u
            RelocationType.MIPS_HI16 -> value and 0xffff0000u
            RelocationType.MIPS_32 -> 0u
            RelocationType.MIPS_GPREL16 -> value and 0xffff0000u
            RelocationType.MIPS_LITERAL -> value and 0xffff0000u
        }
    }

    /**
     * Return the number of bits that are static (i.e. not influenced by the target's address).
     */
    fun staticSize(): UInt {
        return when (type) {
            RelocationType.NONE -> 32u
            RelocationType.MIPS_26 -> 6u
            RelocationType.MIPS_LO16 -> 16u
            RelocationType.MIPS_HI16 -> 16u
            RelocationType.MIPS_32 -> 0u
            RelocationType.MIPS_GPREL16 -> 16u
            RelocationType.MIPS_LITERAL -> 16u
        }
    }

    fun readPartialAddress(word: UInt): MaskedValue {
        assert(type != RelocationType.NONE)
        return when (type) {
            RelocationType.MIPS_26 -> MaskedValue((word and 0x3ffffffu) shl 2, 0xffffffffu)
            RelocationType.MIPS_GPREL16 -> MaskedValue(word and 0xffffu, 0xffffu)
            RelocationType.MIPS_LITERAL -> MaskedValue(word and 0xffffu, 0xffffu)
            RelocationType.MIPS_LO16 -> MaskedValue(word and 0xffffu, 0xffffu)
            RelocationType.MIPS_HI16 -> MaskedValue((word and 0xffffu) shl 16, 0xffff0000u)
            RelocationType.MIPS_32 -> MaskedValue(word, 0xffffffffu)
            else -> throw AssertionError("unsupported relocation")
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
enum class SymbolScope {
    @JsonNames("local")
    LOCAL,

    @JsonNames("global")
    GLOBAL,

    @JsonNames("ee_global")
    EE_GLOBAL,
}

@Serializable
data class JsonSymbol(
    val type: SymbolType,
    val size: UInt,
    val library: String,
    val scope: SymbolScope,
    val multiple: Boolean,
    @JsonNames("version_ref")
    val versionReference: String,
    val versions: List<String>,
    @JsonNames("compiler_versions")
    val compilerVersions: List<String>,
    val relocations: Map<UInt, SymbolRelocation>,
)

class Symbol(
    val type: SymbolType,
    val size: UInt,
    val name: String,
    val scope: SymbolScope,
    val hash: ByteArray,
    val library: String,
    val relocations: Map<UInt, SymbolRelocation>,
) {
    val canAppearMultipleTimes = false

    constructor(symbol: JsonSymbol, name: String, hash: String) : this(
        symbol.type,
        symbol.size,
        name,
        symbol.scope,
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

    override fun toString(): String {
        return "%s@%s (%d)".format(name, hash.toHexString(), size.toLong())
    }

    fun getDependencies(): Set<String> {
        val dependents = mutableSetOf<String>()
        for (relocation in relocations) {
            dependents.add(relocation.value.symbol)
        }
        return dependents
    }

    fun staticSize(): UInt {
        return size * 8u - relocations.values.sumOf { it.staticSize() }
    }

    fun resolveDependencies(memory: ProgramMemory, address: UInt): Map<String, UInt> {
        val dependencies = mutableMapOf<String, MaskedValue>()
        for ((relOffset, relocation) in relocations.filter {
            it.value.type == RelocationType.MIPS_26 && !it.value.symbol.startsWith(
                "."
            )
        }) {
            val word = memory.readWord(address + relOffset)
            val partial = relocation.readPartialAddress(word)
            val relocatedAddress = dependencies.getOrPut(relocation.symbol) { MaskedValue() }
            val success = relocatedAddress.apply(partial)
            assert(success)
        }
        return dependencies.filter { it.value.isFullyDefined() }.mapValues { it.value.toUInt()!! }.toMap()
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
    MIPS_32("MIPS_32"),

    @JsonNames("mips_gprel16")
    MIPS_GPREL16("MIPS_GPREL16"),

    @JsonNames("mips_literal")
    MIPS_LITERAL("MIPS_LITERAL"),
}

@Serializable
data class Relocation(val type: RelocationType, val symbol: String)

@Serializable
data class JsonMatch(val value: UInt, val relocation: Relocation? = null)

@Serializable
data class JsonNext(val match: JsonMatch, val child: JsonNode)

@Serializable
data class MatchSymbol(val library: String, val name: String, val hash: String)

@Serializable
data class JsonNode(val skip: UInt, val offset: UInt, val next: List<JsonNext>, val symbols: List<MatchSymbol>)

class MatchEdge(var nodes: MutableList<MatchNode> = mutableListOf())

interface IMatches {
    fun description(): String
    fun getMatches(value: UInt): List<MatchNode>
    fun count(): UInt
    fun prettyPrint(indent: Int)
}

class MatchNode(
    val offset: UInt,
    val symbols: List<MatchSymbol>,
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
                            stack.addLast(TraversalNode(child.child, false, traversal.depth + 1))
                        }
                    }
                }
            }
            assert(postStack.count() == 1)
            return SymbolTree(postStack[0])
        }
    }

    fun findMatches(memory: ProgramMemory, offset: UInt): List<MatchSymbol> {
        val stack = ArrayDeque(listOf(root))
        val symbols = mutableListOf<MatchSymbol>()
        while (stack.isNotEmpty()) {
            val node = stack.removeLast()
            val value = memory.readWord(offset + node.offset)
            val matches = node.getMatches(value)
            for (match in matches) {
                if (match.isLeaf()) {
                    symbols.addAll(match.symbols)
                } else {
                    stack.add(match)
                }
            }
        }
        return symbols
    }
}

fun makeMask(relocationType: RelocationType): UInt {
    return when (relocationType) {
        RelocationType.NONE -> 0xffffffffu
        RelocationType.MIPS_26 -> 0xfc000000u
        RelocationType.MIPS_LO16 -> 0xffff0000u
        RelocationType.MIPS_HI16 -> 0xffff0000u
        RelocationType.MIPS_GPREL16 -> 0xffff0000u
        RelocationType.MIPS_LITERAL -> 0xffff0000u
        RelocationType.MIPS_32 -> 0u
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
    private val symbols: Map<String, Map<String, Map<String, Symbol>>>
    private val symbolsByName: Map<String, List<Symbol>>
    private val tree: SymbolTree

    init {
        val symbolsJson = (database / "symbols.json").toFile()
        val jsonSymbols =
            Json.decodeFromStream<Map<String, Map<String, Map<String, JsonSymbol>>>>(symbolsJson.inputStream())
        val symbols = mutableMapOf<String, MutableMap<String, MutableMap<String, Symbol>>>()
        val symbolsByName = mutableMapOf<String, MutableList<Symbol>>()
        for ((library, names) in jsonSymbols) {
            for ((name, hashes) in names) {
                for ((hash, symbol) in hashes) {
                    val newSymbol = Symbol(symbol, name, hash)
                    symbols.getOrPut(library) { mutableMapOf() }.getOrPut(name) { mutableMapOf() }[hash] = newSymbol
                    symbolsByName.getOrPut(name) { mutableListOf() }.add(newSymbol)
                }
            }
        }
        this.symbols = symbols
        this.symbolsByName = symbolsByName

        val treeJson = (database / "tree.json").toFile()
        this.tree = SymbolTree.readDatabase(treeJson)
    }

    fun scan(memory: ProgramMemory, offset: UInt): List<Symbol> {
        val candidates = tree.findMatches(memory, offset)
        val symbolList = mutableListOf<Symbol>()
        for ((library, name, hash) in candidates) {
            val symbol = find(library, name, hash) ?: continue
            if (symbol.matches(memory, offset)) {
                symbolList.add(symbol)
            }
        }
        return symbolList
    }

    fun findMatches(memory: ProgramMemory, offset: UInt, name: String): List<Symbol> {
        val candidatesWithName = find(name)
        val candidatesAtAddress = scan(memory, offset).toSet()
        return candidatesWithName.intersect(candidatesAtAddress).toList()
    }

    fun find(library: String, name: String, hash: String): Symbol? {
        val names = symbols[library] ?: return null
        val hashes = names[name] ?: return null
        return hashes[hash]
    }

    fun find(name: String): List<Symbol> {
        return symbolsByName[name] ?: listOf()
    }
}
