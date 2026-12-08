package studio.sculk.connection

import net.kyori.adventure.text.Component
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import java.net.URI
import java.net.URISyntaxException
import java.util.UUID

/** The link kinds the vanilla client labels itself, in its own language. */
@SculkExperimental
public enum class LinkType {
    REPORT_BUG,
    COMMUNITY_GUIDELINES,
    SUPPORT,
    STATUS,
    FEEDBACK,
    COMMUNITY,
    WEBSITE,
    FORUMS,
    NEWS,
    ANNOUNCEMENTS,
}

/** One link in the pause menu's server links screen: a known [type] or a custom [label], and its [url]. */
@SculkExperimental
public class ServerLink private constructor(public val type: LinkType?, public val label: Component?, public val url: URI) {
    override fun equals(other: Any?): Boolean = other is ServerLink && other.type == type && other.label == label && other.url == url

    override fun hashCode(): Int = (type?.hashCode() ?: label.hashCode()) * 31 + url.hashCode()

    override fun toString(): String = "ServerLink(${type ?: label}, $url)"

    @SculkExperimental
    public companion object {
        /** A link the client labels for [type]; [SculkFailure.InvalidInput] for a URL [ServerLinks.checkUrl] refuses. */
        public fun of(type: LinkType, url: String): SculkResult<ServerLink> = ServerLinks.checkUrl(url).let { checked ->
            when (checked) {
                is SculkResult.Success -> SculkResult.success(ServerLink(type, null, checked.value))
                is SculkFailure -> checked
            }
        }

        /**
         * A link with [label], a component built by the plugin: render templates with `sculk-text` first,
         * and never let a player's text become the label of a link other players see.
         */
        public fun of(label: Component, url: String): SculkResult<ServerLink> = ServerLinks.checkUrl(url).let { checked ->
            when (checked) {
                is SculkResult.Success -> SculkResult.success(ServerLink(null, label, checked.value))
                is SculkFailure -> checked
            }
        }
    }
}

/** An ordered list of [ServerLink]s, as one screen shows them. */
@SculkExperimental
public class ServerLinks private constructor(public val links: List<ServerLink>) {
    override fun equals(other: Any?): Boolean = other is ServerLinks && other.links == links

    override fun hashCode(): Int = links.hashCode()

    override fun toString(): String = "ServerLinks($links)"

    /**
     * Collects links and reports the first refused URL from [build]. Every method returns the builder;
     * nothing is validated twice.
     */
    @SculkExperimental
    public class Builder {
        private val links = ArrayList<SculkResult<ServerLink>>()

        /** Adds a link the client labels in its own language, such as [LinkType.WEBSITE]; an invalid [url] fails [build]. */
        public fun link(type: LinkType, url: String): Builder = apply { links += ServerLink.of(type, url) }

        /** Adds a link with its own [label]; an invalid [url] fails [build]. */
        public fun link(label: Component, url: String): Builder = apply { links += ServerLink.of(label, url) }

        /** The links in the order added, or the first failure among them. */
        public fun build(): SculkResult<ServerLinks> {
            val built = ArrayList<ServerLink>(links.size)
            for (link in links) {
                when (link) {
                    is SculkResult.Success -> built += link.value
                    is SculkFailure -> return link
                }
            }
            if (built.size > MAX_LINKS) {
                return SculkFailure.InvalidInput("server links", "at most $MAX_LINKS links", "${built.size}")
            }
            return SculkResult.success(ServerLinks(built))
        }
    }

    @SculkExperimental
    public companion object {
        /** No links: what a server shows when it has none. */
        public val NONE: ServerLinks = ServerLinks(emptyList())

        /** A ceiling well above what the screen can show, so a configuration mistake cannot flood a client. */
        public const val MAX_LINKS: Int = 32

        private const val MAX_URL = 2048

        /** An empty builder. */
        public fun builder(): Builder = Builder()

        /**
         * [url] when it is an absolute `https` or `http` URL with a host, else [SculkFailure.InvalidInput].
         * Other schemes are refused: the client would open a `file:` or custom-scheme link as readily as a
         * web page, and the point of the check is that a link from configuration cannot do that.
         */
        public fun checkUrl(url: String): SculkResult<URI> {
            val location = "server link URL"
            if (url.length > MAX_URL) return SculkFailure.InvalidInput(location, "at most $MAX_URL characters", "${url.length}")
            val uri = try {
                URI(url)
            } catch (malformed: URISyntaxException) {
                return SculkFailure.InvalidInput(location, "a valid URL", "'$url'")
            }
            val scheme = uri.scheme?.lowercase()
            if (scheme != "https" && scheme != "http") {
                return SculkFailure.InvalidInput(location, "an https or http URL", "'$url'")
            }
            if (uri.host.isNullOrEmpty()) return SculkFailure.InvalidInput(location, "a URL with a host", "'$url'")
            return SculkResult.success(uri)
        }
    }
}

/**
 * The server links players see on the pause menu. [global] replaces what every player gets from now
 * on; [perPlayer] lets a provider choose a player's links when they are sent at login; [send]
 * replaces one connected player's links now. Context: any; the platform applies on the right thread.
 */
@SculkExperimental
public interface LinkService {
    /** Replaces the links every player is sent from now on. */
    public fun global(links: ServerLinks)

    /**
     * Adds a provider asked for each player's links as they are sent; null keeps the global ones. The
     * provider runs on a connection thread and must not block.
     */
    public fun perPlayer(provider: (playerId: UUID) -> ServerLinks?): SculkHandle

    /** Sends [links] to [playerId] now; `InvalidInput` when they are not connected. */
    public fun send(playerId: UUID, links: ServerLinks): SculkResult<Unit>
}
