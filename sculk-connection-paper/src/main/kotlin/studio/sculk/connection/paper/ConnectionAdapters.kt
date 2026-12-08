package studio.sculk.connection.paper

import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.event.Event
import org.bukkit.event.player.AsyncPlayerPreLoginEvent
import org.bukkit.plugin.Plugin
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkInternal
import studio.sculk.paper.PaperProbes
import java.util.UUID
import java.util.concurrent.CompletableFuture

/** Reads cookies during `AsyncPlayerPreLoginEvent` through its login connection (Paper 1.21.7+). */
@SculkInternal
public interface LoginCookieAdapter {
    /** Asks the client for the cookie under [key]; completes with null when it has none. */
    public fun retrieve(event: AsyncPlayerPreLoginEvent, key: NamespacedKey): CompletableFuture<ByteArray?>
}

/** A connection in the configuration phase. Every member may be called from any thread. */
@SculkInternal
public interface ConfigurationConnection {
    public val playerId: UUID?
    public val playerName: String?
    public val audience: Audience
    public val isConnected: Boolean

    /** The client's brand where the connection reports one (Paper 26.2+), else null. */
    public val clientBrand: String?

    /** Ends the connection, showing [reason]. */
    public fun disconnect(reason: Component)

    /** Asks the client for the cookie under [key]; completes with null when it has none. */
    public fun retrieveCookie(key: NamespacedKey): CompletableFuture<ByteArray?>

    /** Stores [value] under [key] on the client. */
    public fun storeCookie(key: NamespacedKey, value: ByteArray)
}

/** Paper's configuration hook (1.21.7+). */
@SculkInternal
public interface ConfigurationHookAdapter {
    /**
     * Calls [handler] for every connection entering the configuration phase at the HIGH priority, after
     * `sculk-resourcepack`'s NORMAL listener, on Paper's configuration thread, which may block.
     */
    public fun install(plugin: Plugin, handler: (ConfigurationConnection) -> Unit): SculkHandle
}

/** `AsyncPlayerSpawnLocationEvent` (Paper 1.21.9+). */
@SculkInternal
public interface SpawnAdapter {
    /** [handler] gets the player's id and name, the proposed location and whether they are new; it returns the location to use. */
    public fun install(plugin: Plugin, handler: (UUID?, String?, Location, Boolean) -> Location?): SculkHandle
}

/** `PlayerLinksSendEvent` after it moved from a player to a connection (Paper 1.21.7+). */
@SculkInternal
public interface LinksAdapter {
    /** The player [event] sends links to, or null when it is not a links event or has no player. */
    public fun playerId(event: Event): UUID?
}

/**
 * Loads each adapter by name after probing for every type and member it links against, so a class
 * compiled against the newest anchor is never linked on a server without them. Folia and Canvas fork
 * Paper at their own commit, so the API is probed, never the version.
 */
internal object ConnectionAdapters {
    private const val PACKAGE = "studio.sculk.connection.paper.adapter"

    fun loginCookies(): LoginCookieAdapter? {
        val event = type("org.bukkit.event.player.AsyncPlayerPreLoginEvent") ?: return null
        val connection = type("io.papermc.paper.connection.PlayerLoginConnection") ?: return null
        if (!has(event, "getConnection") || !has(connection, "retrieveCookie", NamespacedKey::class.java)) return null
        return PaperProbes.load(LoginCookieAdapter::class, "$PACKAGE.PaperLoginCookieAdapter")
    }

    fun configuration(): ConfigurationHookAdapter? {
        val event = type("io.papermc.paper.event.connection.configuration.AsyncPlayerConnectionConfigureEvent") ?: return null
        val connection = type("io.papermc.paper.connection.PlayerConfigurationConnection") ?: return null
        val present = has(event, "getConnection") && has(connection, "getAudience") && has(connection, "getProfile") &&
            has(connection, "disconnect", Component::class.java) && has(connection, "isConnected") &&
            has(connection, "retrieveCookie", NamespacedKey::class.java) &&
            has(connection, "storeCookie", NamespacedKey::class.java, ByteArray::class.java)
        if (!present) return null
        val brand = has(connection, "getClientBrandName")
        return Class.forName("$PACKAGE.PaperConfigurationHookAdapter", true, javaClass.classLoader)
            .getDeclaredConstructor(Boolean::class.javaPrimitiveType)
            .newInstance(brand) as ConfigurationHookAdapter
    }

    fun spawn(): SpawnAdapter? {
        val event = type("io.papermc.paper.event.player.AsyncPlayerSpawnLocationEvent") ?: return null
        val connection = type("io.papermc.paper.connection.PlayerConfigurationConnection") ?: return null
        val present = has(event, "getConnection") && has(event, "getSpawnLocation") && has(event, "isNewPlayer") &&
            has(event, "setSpawnLocation", Location::class.java) && has(connection, "getProfile")
        return PaperProbes.loadIf(present, SpawnAdapter::class, "$PACKAGE.PaperSpawnAdapter")
    }

    fun links(): LinksAdapter? {
        val event = type("org.bukkit.event.player.PlayerLinksSendEvent") ?: return null
        type("io.papermc.paper.connection.PlayerGameConnection") ?: return null
        return PaperProbes.loadIf(has(event, "getConnection"), LinksAdapter::class, "$PACKAGE.PaperLinksAdapter")
    }

    private fun type(name: String): Class<*>? =
        if (PaperProbes.classExists(name, javaClass.classLoader)) Class.forName(name, false, javaClass.classLoader) else null

    private fun has(type: Class<*>, name: String, vararg parameters: Class<*>): Boolean = PaperProbes.methodExists(type, name, *parameters)
}
