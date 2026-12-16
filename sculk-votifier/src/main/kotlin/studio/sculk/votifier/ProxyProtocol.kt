package studio.sculk.votifier

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import java.net.Inet4Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets

/** The proxies whose PROXY header is believed: single addresses and ranges, never names, which a resolver could answer for anyone. */
internal class TrustedProxies private constructor(private val ranges: List<Range>) {
    private class Range(private val start: ByteArray, private val bits: Int) {
        operator fun contains(address: InetAddress): Boolean {
            val bytes = address.address
            if (bytes.size != start.size) return false
            val whole = bits / Byte.SIZE_BITS
            if ((0 until whole).any { bytes[it] != start[it] }) return false
            val rest = bits % Byte.SIZE_BITS
            return rest == 0 || (bytes[whole].toInt() xor start[whole].toInt()) and (0xFF shl (Byte.SIZE_BITS - rest)) and 0xFF == 0
        }
    }

    operator fun contains(address: InetAddress): Boolean = ranges.any { address in it }

    companion object {
        fun of(proxies: Collection<String>): SculkResult<TrustedProxies> {
            val ranges = proxies.map { written ->
                range(written.trim()) ?: return SculkFailure.InvalidInput(
                    location = "vote receiver proxies",
                    expected = "an address or a range such as 203.0.113.7, 203.0.113.0/24 or 2001:db8::/32",
                    received = "'$written'",
                    hint = "Name only your proxy's own addresses: whoever connects from them decides which address the limits count.",
                )
            }
            return SculkResult.success(TrustedProxies(ranges))
        }

        // A range of every address would let anyone choose their own.
        private fun range(written: String): Range? {
            val start = literal(written.substringBefore('/'))?.address ?: return null
            val most = start.size * Byte.SIZE_BITS
            val bits = if ('/' in written) written.substringAfter('/').toIntOrNull() else most
            return if (bits in 1..most) Range(start, checkNotNull(bits)) else null
        }

        private val IPV6 = Regex("[0-9A-Fa-f:][0-9A-Fa-f:.]*")
        private val IPV4 = Regex("""(?:(?:25[0-5]|2[0-4]\d|1?\d?\d)(?:\.(?!$)|$)){4}""")

        /** [text] as an address, or null for anything else. */
        fun literal(text: String): InetAddress? {
            // Never a name lookup: the JDK makes none for a text that begins like an address and has a `:`.
            if (!IPV4.matches(text) && (':' !in text || !IPV6.matches(text))) return null
            return try {
                InetAddress.getByName(text)
            } catch (_: UnknownHostException) {
                null
            }
        }
    }
}

/**
 * The PROXY protocol header of HAProxy, versions 1 and 2, that a proxy sends before the bytes it forwards. It is read
 * no further than its own end, as the vote follows at once.
 */
internal object ProxyProtocol {
    sealed interface Header {
        /** Forwarded for [address], or the proxy's own connection, such as a health check, when null. */
        class From(val address: InetAddress?) : Header

        /** Nothing was sent before the connection ended. */
        object Nothing : Header

        object Malformed : Header
    }

    private val V2_SIGNATURE = byteArrayOf(0x0D, 0x0A, 0x0D, 0x0A, 0x00, 0x0D, 0x0A, 0x51, 0x55, 0x49, 0x54, 0x0A)
    private val V1_START = "PROXY ".toByteArray(StandardCharsets.US_ASCII)
    private const val V1_MAX = 107
    private const val V1_PARTS = 6
    private const val MAX_PORT = 65_535

    private const val V2_REST = 4
    private const val V2_VERSION = 2
    private const val V2_LOCAL = 0
    private const val V2_PROXY = 1
    private const val V2_MAX_FAMILY = 3
    private const val V2_MAX_TRANSPORT = 2
    private const val V2_TCP4 = 0x11
    private const val V2_TCP6 = 0x21
    private const val V2_PORTS = 4

    // Addresses and what a proxy adds about itself and TLS; a real header stays far below.
    private const val V2_MAX = 4096

    /** How many bytes [startsIn] needs; a header of either version is longer. */
    const val START_BYTES = 12

    /** Whether a connection whose first two bytes are [head] may begin with a header. */
    fun mayStart(head: ByteArray): Boolean =
        (head[0] == V1_START[0] && head[1] == V1_START[1]) || (head[0] == V2_SIGNATURE[0] && head[1] == V2_SIGNATURE[1])

    /** Whether [bytes] begin with a header of either version. */
    fun startsIn(bytes: ByteArray): Boolean = startsWith(bytes, V1_START) || startsWith(bytes, V2_SIGNATURE)

    /** Reads a header with [read], which fills an array from an offset for a length and returns less only at the end of the stream. */
    fun read(read: (ByteArray, Int, Int) -> Int): Header {
        val start = ByteArray(V2_SIGNATURE.size)
        val count = read(start, 0, start.size)
        return when {
            count == 0 -> Header.Nothing
            count < start.size -> Header.Malformed
            start.contentEquals(V2_SIGNATURE) -> binary(read)
            startsWith(start, V1_START) -> text(start, read)
            else -> Header.Malformed
        }
    }

    private fun startsWith(bytes: ByteArray, start: ByteArray) = bytes.size >= start.size && start.indices.all { bytes[it] == start[it] }

    /** `PROXY TCP4 <from> <to> <port> <port>\r\n`, or `PROXY UNKNOWN` and anything up to the line's end. */
    private fun text(start: ByteArray, read: (ByteArray, Int, Int) -> Int): Header {
        val line = start.copyOf(V1_MAX)
        var size = start.size
        while (line[size - 1] != '\n'.code.toByte()) {
            if (size == V1_MAX || read(line, size, 1) < 1) return Header.Malformed
            size++
        }
        val text = String(line, 0, size, StandardCharsets.US_ASCII)
        if (!text.endsWith("\r\n")) return Header.Malformed
        val parts = text.removeSuffix("\r\n").split(' ')
        if (parts[1] == "UNKNOWN") return Header.From(null)
        if (parts.size != V1_PARTS || parts.drop(V1_PARTS - 2).any { (it.toIntOrNull() ?: -1) !in 0..MAX_PORT }) return Header.Malformed
        val from = TrustedProxies.literal(parts[2])
        val to = TrustedProxies.literal(parts[3])
        val fits = when (parts[1]) {
            "TCP4" -> from is Inet4Address && to is Inet4Address
            "TCP6" -> from != null && to != null && ':' in parts[2] && ':' in parts[3]
            else -> false
        }
        return if (fits) Header.From(from) else Header.Malformed
    }

    private fun binary(read: (ByteArray, Int, Int) -> Int): Header {
        val fixed = ByteArray(V2_REST)
        if (read(fixed, 0, fixed.size) < fixed.size) return Header.Malformed
        val command = fixed[0].toInt() and 0x0F
        val length = (fixed[2].toInt() and 0xFF shl Byte.SIZE_BITS) or (fixed[3].toInt() and 0xFF)
        if (fixed[0].toInt() shr 4 and 0x0F != V2_VERSION || command > V2_PROXY || length > V2_MAX) return Header.Malformed
        val rest = ByteArray(length)
        if (read(rest, 0, length) < length) return Header.Malformed
        // A proxy's own connection names no address, whatever the rest says.
        if (command == V2_LOCAL) return Header.From(null)
        val kind = fixed[1].toInt() and 0xFF
        if (kind shr 4 > V2_MAX_FAMILY || kind and 0x0F > V2_MAX_TRANSPORT) return Header.Malformed
        val size = when (kind) {
            V2_TCP4 -> 4

            V2_TCP6 -> 16

            // No TCP address to name, which the protocol has the receiver treat as the proxy's own connection.
            else -> 0
        }
        return when {
            size == 0 -> Header.From(null)
            length < 2 * size + V2_PORTS -> Header.Malformed
            else -> Header.From(InetAddress.getByAddress(rest.copyOf(size)))
        }
    }
}
