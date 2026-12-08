package studio.sculk.packet

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.packet.spi.PacketKeys

class PacketKeysTest {
    // The protocol's packing: x in the top 26 bits, then z in 26, then y in 12.
    private fun packBlock(x: Int, y: Int, z: Int): Long =
        ((x.toLong() and 0x3FFFFFF) shl 38) or ((z.toLong() and 0x3FFFFFF) shl 12) or (y.toLong() and 0xFFF)

    // A section: x in the top 22 bits, then z in 22, then y in 20.
    private fun packSection(x: Int, y: Int, z: Int): Long =
        ((x.toLong() and 0x3FFFFF) shl 42) or ((z.toLong() and 0x3FFFFF) shl 20) or (y.toLong() and 0xFFFFF)

    @Test
    fun `a packed block position keys the chunk it lies in, on either side of zero`() {
        for ((x, y, z) in listOf(Triple(1, 64, 1), Triple(-1, -64, -1), Triple(-17, 319, 33), Triple(29_999_999, 0, -29_999_999))) {
            val at = BlockPosition(x, y, z)
            assertEquals(PacketKeys.chunk(at.chunkX, at.chunkZ), PacketKeys.block(packBlock(x, y, z)), "$at")
        }
    }

    @Test
    fun `a packed chunk section keys its chunk, on either side of zero`() {
        for ((x, y, z) in listOf(Triple(0, 4, 0), Triple(-1, -4, -1), Triple(-1_875_000, 19, 1_874_999))) {
            assertEquals(PacketKeys.chunk(x, z), PacketKeys.section(packSection(x, y, z)), "$x $y $z")
        }
    }

    @Test
    fun `no real chunk or entity key is the missing key`() {
        assertEquals(false, PacketKeys.chunk(-1_875_000, 0) == PacketKeys.NONE || PacketKeys.entity(Int.MIN_VALUE) == PacketKeys.NONE)
    }
}
