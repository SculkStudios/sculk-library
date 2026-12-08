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
import java.util.UUID
import java.util.concurrent.CompletableFuture

/** Reads cookies during `AsyncPlayerPreLoginEvent` through its login connection (Paper 1.21.7+). Not API. */
@SculkInternal
public interface LoginCookieAdapter {
    public fun retrieve(event: AsyncPlayerPreLoginEvent, key: NamespacedKey): CompletableFuture<ByteArray?>
}

/** A connection in the configuration phase. Not API. Every member may be called from any thread. */
@SculkInternal
public interface ConfigurationConnection {
    public val playerId: UUID?
    public val playerName: String?
    public val audience: Audience
    public val isConnected: Boolean

    /** The client's brand where the connection reports one (Paper 26.2+), else null. */
    public val clientBrand: String?

    public fun disconnect(reason: Component)

    public fun retrieveCookie(key: NamespacedKey): CompletableFuture<ByteArray?>

    public fun storeCookie(key: NamespacedKey, value: ByteArray)
}

/** Paper's configuration hook (1.21.7+). Not API. */
@SculkInternal
public interface ConfigurationHookAdapter {
    /**
     * Calls [handler] for every connection entering the configuration phase at the HIGH priority, after
     * `sculk-resourcepack`'s NORMAL listener, on Paper's configuration thread, which may block.
     */
    public fun install(plugin: Plugin, handler: (ConfigurationConnection) -> Unit): SculkHandle
}

/** `AsyncPlayerSpawnLocationEvent` (Paper 1.21.9+). Not API. */
@SculkInternal
public interface SpawnAdapter {
    /** [handler] gets the player's id and name, the proposed location and whether they are new; it returns the location to use. */
    public fun install(plugin: Plugin, handler: (UUID?, String?, Location, Boolean) -> Location?): SculkHandle
}

/** `PlayerLinksSendEvent` after it moved from a player to a connection (Paper 1.21.7+). Not API. */
@SculkInternal
public interface LinksAdapter {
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
        return load("PaperLoginCookieAdapter")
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
        return if (present) load("PaperSpawnAdapter") else null
    }

    fun links(): LinksAdapter? {
        val event = type("org.bukkit.event.player.PlayerLinksSendEvent") ?: return null
        type("io.papermc.paper.connection.PlayerGameConnection") ?: return null
        return if (has(event, "getConnection")) load("PaperLinksAdapter") else null
    }

    private fun <T> load(name: String): T {
        @Suppress("UNCHECKED_CAST")
        return Class.forName("$PACKAGE.$name", true, javaClass.classLoader).getDeclaredConstructor().newInstance() as T
    }

    private fun type(name: String): Class<*>? = try {
        Class.forName(name, false, javaClass.classLoader)
    } catch (missing: ClassNotFoundException) {
        null
    }

    private fun has(type: Class<*>, name: String, vararg parameters: Class<*>): Boolean = try {
        type.getMethod(name, *parameters)
        true
    } catch (missing: NoSuchMethodException) {
        false
    }
}
