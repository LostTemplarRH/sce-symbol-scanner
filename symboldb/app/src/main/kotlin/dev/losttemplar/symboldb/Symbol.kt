package dev.losttemplar.symboldb

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames
import java.security.MessageDigest

private fun convertVersions(versions: Collection<String>): Set<Version> {
    return versions.map { Version.fromString(it)!! }.toSet()
}

@Serializable
enum class SymbolType {
    @JsonNames("function")
    FUNCTION,

    @JsonNames("variable")
    VARIABLE,
}

data class SymbolRelocation(val symbol: String, val type: RelocationType, val scope: RelocationScope) {
    constructor (jsonRelocation: JsonRelocation) : this(
        jsonRelocation.symbol,
        jsonRelocation.type,
        jsonRelocation.scope ?: RelocationScope.INTERNAL
    )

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

class Symbol(
    val type: SymbolType,
    val size: UInt,
    val name: String,
    val scope: SymbolScope,
    val isInterface: Boolean,
    val hash: ByteArray,
    val variantHash: UInt,
    val library: String,
    val libraryVersions: Set<Version>,
    val relocations: Map<UInt, SymbolRelocation>,
) {
    val canAppearMultipleTimes = false

    constructor(symbol: JsonSymbol, name: String, hash: String, variantHash: UInt) : this(
        symbol.type,
        symbol.size,
        name,
        symbol.scope,
        symbol.isInterface,
        hash.hexToByteArray(),
        variantHash,
        symbol.library,
        convertVersions(symbol.versions),
        symbol.relocations.mapValues { SymbolRelocation(it.value) }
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

    fun uniqueName(): String =
        "%s.%s:%s.%04x".format(
            library,
            name,
            hash.toHexString().slice(0..<4),
            variantHash.toLong() ushr 16,
        )

    override fun toString(): String {
        return "%s[%d]".format(
            uniqueName(),
            size.toLong(),
        )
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

    fun resolveDependencies(memory: ProgramMemory, address: UInt): Map<String, SymbolDependency> {
        val dependencies = mutableMapOf<String, Triple<MaskedValue, Boolean, Boolean>>()
        for ((relOffset, relocation) in relocations.filter {
            it.value.type == RelocationType.MIPS_26 && !it.value.symbol.startsWith(
                "."
            )
        }) {
            val word = memory.readWord(address + relOffset)
            val partial = relocation.readPartialAddress(word)
            val masked = dependencies.getOrPut(relocation.symbol) { Triple(MaskedValue(), false, false) }.first
            val success = masked.apply(partial)
            dependencies[relocation.symbol] =
                Triple(
                    masked,
                    dependencies[relocation.symbol]!!.second || relocation.scope == RelocationScope.LIBRARY,
                    dependencies[relocation.symbol]!!.third || relocation.scope == RelocationScope.EXTERNAL
                )
            assert(success)
        }
        return dependencies.filter { it.value.first.isFullyDefined() }
            .mapValues { SymbolDependency(it.value.first.toUInt()!!, it.value.second, it.value.third) }
            .toMap()
    }
}
