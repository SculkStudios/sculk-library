package studio.sculk.resourcepack

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.util.Properties

/**
 * A resource pack the Sculk Gradle plugin built into this plugin's jar (`sculk { resourcePack { } }`):
 * `META-INF/sculk/resourcepacks/<name>.properties` with its SHA-1 and size, beside either the zip itself or
 * the [url] it was uploaded to.
 *
 * A pack with bytes is published through a [PackHost] at startup; a pack with a URL becomes a descriptor
 * directly. Reading the jar is I/O: call [load] and [bytes] off every game thread.
 */
@SculkExperimental
public class BundledPack private constructor(
    /** The pack's name, as the build set it (1 to 64 of `a-z`, `0-9`, `_`, `-`, `.`). */
    public val name: String,
    /** The SHA-1 of the zip the build produced. */
    public val sha1: Sha1,
    /** The zip's size in bytes. */
    public val size: Long,
    /** Where the build said the zip is uploaded, or null when the zip is in the jar. */
    public val url: URI?,
    private val file: String?,
    private val loader: ClassLoader,
) {
    /** Whether the zip itself is in the jar. */
    public val embedded: Boolean get() = file != null

    /**
     * The zip from the jar, checked against [sha1]; [SculkFailure.InvalidInput] when the jar holds no zip for
     * this pack or a different one.
     */
    public fun bytes(): SculkResult<ByteArray> {
        val path = file?.let { DIRECTORY + it }
            ?: return SculkFailure.InvalidInput("bundled pack $name", "a zip in the jar", "only a URL: $url")
        val bytes = try {
            loader.getResourceAsStream(path)?.use { it.readBytes() }
        } catch (unreadable: IOException) {
            return SculkFailure.InvalidInput(path, "a readable zip", unreadable.message ?: "an I/O error")
        } ?: return SculkFailure.InvalidInput(path, "a zip in the jar", "no such resource")
        val actual = Sha1.of(bytes)
        return if (actual == sha1) SculkResult.success(bytes) else SculkFailure.InvalidInput(path, "SHA-1 $sha1", actual.hex)
    }

    /** Publishes the embedded zip through [host], which returns the URL clients download it from. */
    public suspend fun publish(host: PackHost): SculkResult<HostedPack> = when (val read = bytes()) {
        is SculkResult.Success -> host.publish(name, read.value)
        is SculkFailure -> read
    }

    /** The pack at its build-time [url] as a [HostedPack], or [SculkFailure.InvalidInput] when it has none. */
    public fun hosted(): SculkResult<HostedPack> {
        val at = url ?: return SculkFailure.InvalidInput("bundled pack $name", "a URL", "a zip to publish through a PackHost")
        return SculkResult.success(HostedPack(name, at, sha1, size))
    }

    /**
     * The glyphs the build declared for this pack (`sculk { resourcePack { glyph(...) } }`), from
     * `<name>.glyphs.json` beside it, for [studio.sculk.text.Text.withGlyphs]. [Glyphs.EMPTY][studio.sculk.text.Glyphs.EMPTY]
     * with no shift font when the build declared none; [SculkFailure.InvalidInput] when the file is unreadable or malformed.
     */
    public fun glyphs(): SculkResult<studio.sculk.text.Glyphs> {
        val path = "$DIRECTORY$name.glyphs.json"
        val text = try {
            loader.getResourceAsStream(path)?.use { String(it.readBytes(), Charsets.UTF_8) }
        } catch (unreadable: IOException) {
            return SculkFailure.InvalidInput(path, "a readable glyph manifest", unreadable.message ?: "an I/O error")
        } ?: return SculkResult.success(studio.sculk.text.Glyphs.of(emptyList(), shiftFont = null))
        return when (val manifest = studio.sculk.resourcepack.model.GlyphManifest.parse(text)) {
            is SculkResult.Success -> SculkResult.success(manifest.value.toGlyphs())
            is SculkFailure -> manifest
        }
    }

    override fun toString(): String = "BundledPack($name, $sha1, $size bytes${url?.let { ", $it" } ?: ""})"

    @SculkExperimental
    public companion object {
        /** The jar directory the Gradle plugin writes packs into. */
        public const val DIRECTORY: String = "META-INF/sculk/resourcepacks/"

        /**
         * The pack named [name] in the jar [loader] reads, usually the plugin's own class loader; fails with
         * [SculkFailure.InvalidInput] when the jar has no such pack or its description is malformed.
         */
        public fun load(name: String, loader: ClassLoader): SculkResult<BundledPack> {
            val path = "$DIRECTORY$name.properties"
            val properties = Properties()
            try {
                loader.getResourceAsStream(path)?.use { properties.load(it) }
                    ?: return SculkFailure.InvalidInput(path, "a pack the build bundled", "no such resource")
            } catch (unreadable: IOException) {
                return SculkFailure.InvalidInput(path, "a readable pack description", unreadable.message ?: "an I/O error")
            }
            val sha1 = properties.getProperty("sha1")?.takeIf { it.length == SHA1_HEX && it.all { c -> c in "0123456789abcdef" } }
                ?: return SculkFailure.InvalidInput(path, "sha1 as forty lower-case hex digits", properties.getProperty("sha1") ?: "none")
            val size = properties.getProperty("size")?.toLongOrNull()?.takeIf { it >= 0 }
                ?: return SculkFailure.InvalidInput(path, "size in bytes", properties.getProperty("size") ?: "none")
            val file = properties.getProperty("file")?.takeIf { '/' !in it && '\\' !in it && it != ".." }
            val url = properties.getProperty("url")?.let { text ->
                try {
                    URI(text).takeIf { it.scheme == "https" || it.scheme == "http" }
                } catch (malformed: URISyntaxException) {
                    null
                } ?: return SculkFailure.InvalidInput(path, "an http or https url", text)
            }
            if (file == null && url == null) return SculkFailure.InvalidInput(path, "a file or a url", "neither")
            return SculkResult.success(BundledPack(properties.getProperty("name") ?: name, Sha1.parse(sha1), size, url, file, loader))
        }

        private const val SHA1_HEX = 40
    }
}
