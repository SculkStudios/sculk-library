package studio.sculk.resourcepack

import studio.sculk.annotation.SculkExperimental
import java.net.URI
import java.security.MessageDigest
import java.util.UUID

/** A SHA-1 digest as forty lower-case hex digits, the hash a client checks a downloaded pack against. */
@SculkExperimental
@JvmInline
public value class Sha1 private constructor(public val hex: String) {
    override fun toString(): String = hex

    @SculkExperimental
    public companion object {
        private val HEX = Regex("[0-9a-f]{40}")

        /** The SHA-1 of [bytes]. */
        public fun of(bytes: ByteArray): Sha1 =
            Sha1(MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) })

        /** [hex] as a digest, upper case accepted; anything but forty hex digits throws [IllegalArgumentException]. */
        public fun parse(hex: String): Sha1 {
            val lower = hex.lowercase()
            require(HEX.matches(lower)) { "A SHA-1 is forty hex digits, not '$hex'." }
            return Sha1(lower)
        }
    }
}

/**
 * One resource pack as a client is offered it: its [id], where it downloads from, the SHA-1 the client
 * checks the download against, an optional [prompt] and whether it is [required].
 *
 * [prompt] is a trusted MiniMessage template, rendered for each player with `Text.render` and the
 * placeholder `<player>` (the player's name, unparsed). Never build it from a value. A required pack
 * makes a vanilla client disconnect itself when declined; what the server does about any other
 * outcome is the [RequiredPackPolicy] of the pack's [JoinPack].
 *
 * Two descriptors with the same [id] are the same pack to the client: offering one replaces the
 * other. Use [PackIds] for stable ids, and distinct ones for proxy and backend packs.
 */
@SculkExperimental
public class PackDescriptor(
    public val id: UUID,
    public val url: URI,
    public val sha1: Sha1,
    public val prompt: String? = null,
    public val required: Boolean = false,
) {
    init {
        require(url.scheme == "http" || url.scheme == "https") { "A pack URL is http or https, not '$url'." }
        require(url.host != null) { "A pack URL names a host, not '$url'." }
    }

    override fun equals(other: Any?): Boolean =
        other is PackDescriptor && other.id == id && other.url == url && other.sha1 == sha1 && other.prompt == prompt &&
            other.required == required

    override fun hashCode(): Int = id.hashCode() * 31 + sha1.hashCode()

    override fun toString(): String = "PackDescriptor($id, $url, $sha1${if (required) ", required" else ""})"
}

/**
 * Stable pack ids derived from names, so a pack keeps its id across restarts and a client that already
 * holds it does not download it again. Backend and proxy packs come from separate name spaces: a
 * proxy pack never shares an id with a backend pack of the same name, so neither replaces the other.
 */
@SculkExperimental
public object PackIds {
    /** The id of the backend (Paper) pack named [name] by [owner], usually the plugin's name. */
    public fun server(owner: String, name: String): UUID = derive("server", owner, name)

    /** The id of the proxy (Velocity) pack named [name] by [owner]. */
    public fun proxy(owner: String, name: String): UUID = derive("proxy", owner, name)

    private fun derive(side: String, owner: String, name: String): UUID {
        require(owner.isNotBlank() && name.isNotBlank()) { "A pack owner and name are not blank." }
        return UUID.nameUUIDFromBytes("sculk:resourcepack:$side:${owner.length}:$owner:$name".toByteArray(Charsets.UTF_8))
    }
}
