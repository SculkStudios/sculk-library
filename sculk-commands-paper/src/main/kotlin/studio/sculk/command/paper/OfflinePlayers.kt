@file:OptIn(SculkExperimental::class)

package studio.sculk.command.paper

import io.papermc.paper.command.brigadier.CommandSourceStack
import org.bukkit.Bukkit
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.command.ArgumentRef
import studio.sculk.command.ArgumentShape
import studio.sculk.command.ArgumentType
import studio.sculk.command.CommandBuilder
import studio.sculk.command.CommandSource
import studio.sculk.command.Suggestions
import java.util.UUID

/** A player known by [name] and [uuid], online or not, as [offlinePlayer] resolves one. */
@SculkExperimental
public data class KnownPlayer(public val uuid: UUID, public val name: String)

/**
 * Players a plugin knows beyond the server's own cache, such as everyone in its database, for
 * [offlinePlayer]. Implement it over whatever the plugin already stores.
 */
@SculkExperimental
public interface PlayerLookup {
    /**
     * The player last known as [name], compared ignoring case, or null when the plugin knows none. Called
     * on Async, only for a name that is neither online nor in the server's user cache, so it may suspend
     * for I/O.
     */
    public suspend fun find(name: String): KnownPlayer?

    /**
     * Up to [limit] names starting with [prefix], ignoring case, for completions. Called as the sender
     * types, on the thread that asks: answer from memory and never block.
     */
    public fun suggest(prefix: String, limit: Int): List<String> = emptyList()
}

/**
 * A player by name, online or not, for commands that edit offline players' data: an online player
 * first, then the server's user cache, which holds everyone who has joined, then [lookup]. Never asks
 * Mojang, so the command never waits on the network and a name nobody here knows is refused with the
 * invalid-argument message. The online player and the cache are read on the sender's thread; a name
 * neither knows goes to [lookup] on Async before the executor starts on the sender's thread.
 *
 * Suggests the online players the sender can see, then names from [lookup], at most [suggestionLimit]
 * in all. The server's cache offers no list of its names, so names of offline players are suggested
 * only through [lookup].
 */
@SculkExperimental
public fun CommandBuilder.offlinePlayer(name: String, lookup: PlayerLookup? = null, suggestionLimit: Int = 50): ArgumentRef<KnownPlayer> {
    require(suggestionLimit >= 0) { "a suggestion limit is zero or more, not $suggestionLimit" }
    return argument(name, OfflinePlayerArgument(lookup, suggestionLimit))
}

/** The players the server itself knows; [BukkitPlayers] on a server, a table in tests. */
internal interface ServerPlayers {
    /** The online or cached player [name] names, ignoring case; never blocks. */
    fun find(name: String): KnownPlayer?

    /** The names of the online players [sender] can see. */
    fun onlineNames(sender: CommandSender?): List<String>
}

internal object BukkitPlayers : ServerPlayers {
    // getOfflinePlayerIfCached reads the online players, then the user cache; neither reaches the network.
    override fun find(name: String): KnownPlayer? {
        val player = Bukkit.getOfflinePlayerIfCached(name) ?: return null
        return KnownPlayer(player.uniqueId, player.name ?: name)
    }

    override fun onlineNames(sender: CommandSender?): List<String> {
        val viewer = sender as? Player
        return Bukkit.getOnlinePlayers().filter { viewer == null || viewer.canSee(it) }.map { it.name }
    }
}

/**
 * Brigadier reads the name as a plain word, so parsing on every keystroke costs nothing; the name is
 * resolved once, when the command runs.
 */
internal class OfflinePlayerArgument(
    val lookup: PlayerLookup?,
    private val limit: Int,
    private val server: ServerPlayers = BukkitPlayers,
) : ArgumentType<KnownPlayer> {
    override val shape: ArgumentShape get() = ArgumentShape.WORD

    override val expected: String get() = "a player who has joined this server"

    /** The player [written] names among those online and in the server's cache. */
    fun resolveNow(written: String): KnownPlayer? = server.find(written)

    /** [resolveNow], then [lookup]; suspends only for the lookup. */
    suspend fun resolve(written: String): KnownPlayer? = resolveNow(written) ?: lookup?.find(written)

    /** Online and cached players only: a parse cannot wait for [lookup]. */
    override fun parse(text: String, source: CommandSource): SculkResult<KnownPlayer> =
        resolveNow(text)?.let { SculkResult.success(it) } ?: SculkFailure.InvalidInput("argument", expected, "'$text'")

    override fun suggest(suggestions: Suggestions) {
        if (limit == 0) return
        val typed = suggestions.partial
        val sender = (suggestions.source.platformSender as? CommandSourceStack)?.sender
        val names = LinkedHashSet<String>()
        server.onlineNames(sender).filter { it.startsWith(typed, ignoreCase = true) }.sortedBy { it.lowercase() }.forEach {
            if (names.size < limit) names += it
        }
        if (names.size < limit) lookup?.suggest(typed, limit - names.size)?.forEach { if (names.size < limit) names += it }
        suggestions.addAll(names)
    }
}
