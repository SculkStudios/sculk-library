package studio.sculk.packet.spi

import studio.sculk.annotation.SculkInternal
import studio.sculk.packet.TrackedWaypoint
import java.io.ByteArrayOutputStream

/**
 * [TrackedWaypoint] in the protocol's own encoding, for a backend that has no wrapper for it and lets
 * the server's codec read these bytes instead. Not API.
 *
 * The layout is Minecraft's `ClientboundTrackedWaypointPacket` from 1.21.6 to 26.3, as PacketEvents
 * 2.14.0 writes it: the operation, the identifier as an either of UUID or string, the icon's style
 * and optional RGB colour, then the kind of target and its data.
 */
@SculkInternal
public object WaypointWire {
    private const val UUID_IDENTIFIER = 1
    private const val EMPTY = 0
    private const val VEC3I = 1

    public fun encode(packet: TrackedWaypoint): ByteArray {
        val out = ByteArrayOutputStream()
        varInt(out, packet.action.ordinal)
        out.write(UUID_IDENTIFIER)
        long(out, packet.id.mostSignificantBits)
        long(out, packet.id.leastSignificantBits)
        string(out, packet.style)
        val color = packet.color
        if (color == null) {
            out.write(0)
        } else {
            out.write(1)
            int(out, color)
        }
        val position = packet.position
        if (position == null) {
            varInt(out, EMPTY)
        } else {
            varInt(out, VEC3I)
            varInt(out, position.x)
            varInt(out, position.y)
            varInt(out, position.z)
        }
        return out.toByteArray()
    }

    private fun varInt(out: ByteArrayOutputStream, value: Int) {
        var rest = value
        while (rest and 0x7F.inv() != 0) {
            out.write((rest and 0x7F) or 0x80)
            rest = rest ushr 7
        }
        out.write(rest)
    }

    private fun long(out: ByteArrayOutputStream, value: Long) {
        for (shift in 56 downTo 0 step 8) out.write((value ushr shift).toInt() and 0xFF)
    }

    private fun int(out: ByteArrayOutputStream, value: Int) {
        for (shift in 24 downTo 0 step 8) out.write((value ushr shift) and 0xFF)
    }

    private fun string(out: ByteArrayOutputStream, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        varInt(out, bytes.size)
        out.write(bytes)
    }
}
