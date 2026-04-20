package ps2_sdk_analysis

import dev.losttemplar.symboldb.ProgramMemory
import ghidra.program.model.mem.Memory
import ghidra.program.model.address.Address
import ghidra.program.model.mem.MemoryBlock

class GhidraProgramMemory(val memory: Memory, val start: Address, val size: UInt) : ProgramMemory {
    init {
        val end = start.add(size.toLong() - 1)
        if (!memory.contains(start, end)) {
            throw IllegalArgumentException("address range not part of memory")
        }
    }

    private fun convert(address: Address): UInt = address.offset.toUInt()
    private fun convert(offset: UInt): Address = start.add(offset.toLong())

    override fun readWord(offset: UInt): UInt {
        return memory.getInt(convert(offset)).toUInt()
    }

    override fun extract(offset: UInt, size: UInt): ByteArray {
        val bytes = ByteArray(size.toInt())
        memory.getBytes(convert(offset), bytes)
        return bytes
    }

    override fun size(): UInt = size

    override fun toOffset(address: UInt): UInt =
        memory.minAddress.addressSpace.getAddress(address.toLong()).subtract(start).toUInt()

    override fun toAddress(offset: UInt): UInt = start.add(offset.toLong()).offset.toUInt()

    override fun isNotExecutable(address: UInt): Boolean {
        val block = memory.getBlock(convert(toAddress(address))) ?: return true
        return (block.flags and MemoryBlock.EXECUTE) == 0
    }

    override fun getStart(): UInt = start.offset.toUInt()

    override fun getEnd(): UInt = start.add(size.toLong()).offset.toUInt()

}
