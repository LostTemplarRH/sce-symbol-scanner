package dev.losttemplar.symboldb

interface ProgramMemory {
    fun readWord(offset: UInt): UInt
    fun extract(offset: UInt, size: UInt): ByteArray
    fun size(): UInt
    fun toOffset(address: UInt): UInt
    fun toAddress(offset: UInt): UInt
    fun isNotExecutable(address: UInt): Boolean
    fun getStart(): UInt
    fun getEnd(): UInt
}

fun ByteArray.getUIntAt(index: Int): UInt {
    require(index >= 0 && index + 4 <= this.size) { "Index out of bounds for UInt" }
    return ((this[index].toUInt() and 0xFFu) or ((this[index + 1].toUInt() and 0xFFu) shl 8) or ((this[index + 2].toUInt() and 0xFFu) shl 16) or ((this[index + 3].toUInt() and 0xFFu) shl 24))
}

fun ByteArray.setUIntAt(index: Int, value: UInt) {
    require(index >= 0 && index + 4 <= this.size) { "Index out of bounds for UInt" }
    this[index] = (value and 0xFFu).toByte()
    this[index + 1] = ((value shr 8) and 0xFFu).toByte()
    this[index + 2] = ((value shr 16) and 0xFFu).toByte()
    this[index + 3] = ((value shr 24) and 0xFFu).toByte()
}
