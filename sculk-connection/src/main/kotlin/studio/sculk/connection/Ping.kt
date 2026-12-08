package studio.sculk.connection

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.JoinConfiguration
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.text.GlyphWidths
import studio.sculk.text.Text
import java.net.InetAddress
import java.nio.ByteBuffer
import java.util.Base64

/**
 * Renders the two lines of a server-list description. Lines are trusted templates (code,
 * configuration); values enter only as unparsed placeholders through [Text], so a player name or a
 * MOTD fragment from a database is printed, never obeyed. Do not use `<sprite>` or `<head>` in a
 * MOTD: Minecraft 26.1 clients drop object components from it.
 */
@SculkExperimental
public class Motd(
    private val text: Text = Text.DEFAULT,
    private val widths: GlyphWidths = GlyphWidths.DEFAULT,
    /** The width centring aims at, in pixels. */
    private val lineWidth: Int = LINE_WIDTH,
) {
    /**
     * [lines], at most [MAX_LINES], rendered with [values] and joined by a line break; each centred in
     * [lineWidth] when [centred]. More lines than the list shows throws, since templates come from code
     * or validated configuration.
     */
    public fun render(lines: List<String>, values: Map<String, Any?> = emptyMap(), centred: Boolean = false): Component {
        require(lines.size <= MAX_LINES) { "A server-list description shows $MAX_LINES lines, but ${lines.size} were given." }
        val rendered = lines.map { line ->
            val component = text.render(line, values)
            if (centred) widths.centre(component, lineWidth) else component
        }
        return Component.join(JoinConfiguration.newlines(), rendered)
    }

    @SculkExperimental
    public companion object {
        public const val MAX_LINES: Int = 2

        /** The description column of a server-list entry in the vanilla client: the 305-pixel row less the 32-pixel icon and its margin. */
        public const val LINE_WIDTH: Int = 270
    }
}

/** A server icon: a 64 by 64 PNG, as the server list requires. */
@SculkExperimental
public class Favicon private constructor(private val png: ByteArray) {
    /** A copy of the PNG's bytes. */
    public val bytes: ByteArray get() = png.copyOf()

    /** The `data:image/png;base64,` form the status response carries. */
    public val dataUri: String get() = "data:image/png;base64," + Base64.getEncoder().encodeToString(png)

    override fun toString(): String = "Favicon(${png.size} bytes)"

    @SculkExperimental
    public companion object {
        public const val SIZE: Int = 64
        private val SIGNATURE = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10)

        // Large enough for any 64x64 RGBA image the client would draw; refuses arbitrary blobs.
        private const val MAX_BYTES = 64 * 1024

        /** [png] when it is a PNG image exactly [SIZE] by [SIZE] pixels, else [SculkFailure.InvalidInput]. */
        public fun png(png: ByteArray): SculkResult<Favicon> {
            val location = "server icon"
            if (png.size > MAX_BYTES) return SculkFailure.InvalidInput(location, "at most $MAX_BYTES bytes", "${png.size} bytes")
            if (png.size < 24 || !png.copyOfRange(0, 8).contentEquals(SIGNATURE) || String(png, 12, 4, Charsets.US_ASCII) != "IHDR") {
                return SculkFailure.InvalidInput(location, "a PNG image", "${png.size} bytes that are not one")
            }
            val header = ByteBuffer.wrap(png, 16, 8)
            val width = header.int
            val height = header.int
            if (width != SIZE || height != SIZE) {
                return SculkFailure.InvalidInput(location, "a ${SIZE}x$SIZE image", "${width}x$height")
            }
            return SculkResult.success(Favicon(png.copyOf()))
        }
    }
}

/** Who is pinging: the address they connect from, the host name they typed, and their protocol. */
@SculkExperimental
public data class PingRequest(
    public val address: InetAddress?,
    /** The host the client typed, without the port, when it sent one. */
    public val virtualHost: String?,
    /** The client's protocol number, or -1 when the platform does not report it. */
    public val protocolVersion: Int,
)

/**
 * What a ping answers with. Every null field keeps what the server or proxy would have sent.
 * [sample] names are shown as given in the hover list; they are plain text, not MiniMessage.
 */
@SculkExperimental
public data class PingResponse(
    public val description: Component? = null,
    /** The version text shown in place of the player count when the client's protocol differs. */
    public val versionName: String? = null,
    public val onlinePlayers: Int? = null,
    public val maxPlayers: Int? = null,
    public val sample: List<String>? = null,
    /** Hides the player count and sample, as `???` in the list. */
    public val hidePlayers: Boolean = false,
    public val favicon: Favicon? = null,
    /**
     * How to reach the server's operators, which Minecraft 26.4 clients show in the server list. Only a
     * Paper 26.4 or later server sends it; older servers and Velocity 4.3 ignore it.
     */
    public val contact: String? = null,
) {
    init {
        require(onlinePlayers == null || onlinePlayers >= 0) { "onlinePlayers must not be negative, but was $onlinePlayers." }
        require(maxPlayers == null || maxPlayers >= 0) { "maxPlayers must not be negative, but was $maxPlayers." }
        require(sample == null || sample.size <= MAX_SAMPLE) { "The sample holds at most $MAX_SAMPLE names, but had ${sample?.size}." }
    }

    @SculkExperimental
    public companion object {
        /** Vanilla sends at most 12 names in a sample. */
        public const val MAX_SAMPLE: Int = 12

        /** Changes nothing. */
        public val UNCHANGED: PingResponse = PingResponse()
    }
}

/**
 * Answers server-list pings. The handler runs on the network thread that received the ping, and a
 * slow handler delays every ping behind it: it must not block, query a database or wait on another
 * thread. Read counts and text from values kept current elsewhere.
 */
@SculkExperimental
public fun interface PingHandler {
    /** The response for [request]. Called on the network thread that received the ping, so it must not block. */
    public fun respond(request: PingRequest): PingResponse
}
