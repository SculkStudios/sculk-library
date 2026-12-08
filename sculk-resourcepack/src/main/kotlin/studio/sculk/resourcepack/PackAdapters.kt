package studio.sculk.resourcepack

import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import org.bukkit.plugin.Plugin
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkInternal
import java.util.UUID

/** Paper's configuration-phase hook, from Paper 1.21.7. */
@SculkInternal
public interface ConfigurationAdapter {
    /**
     * Calls [handler] for every connection entering the configuration phase, on the thread Paper
     * configures it on. The connection waits until [handler] returns, so [handler] may block.
     */
    public fun install(plugin: Plugin, handler: (ConfiguringConnection) -> Unit): SculkHandle
}

/** A connection in the configuration phase. Every member may be called from any thread. */
@SculkInternal
public interface ConfiguringConnection {
    /** The profile's id, which the player keeps once they join; null for a profile without one. */
    public val playerId: UUID?

    public val playerName: String?

    /** Sends packs and receives their statuses before the player exists. */
    public val audience: Audience

    public val isConnected: Boolean

    /** Ends the connection, showing [reason]. */
    public fun disconnect(reason: Component)
}

/**
 * Loads the adapter by name after probing for every type and member it links against, so the class
 * compiled against the newest anchor is never linked on a server without them.
 */
internal object PackAdapters {
    private const val CONFIGURATION = "studio.sculk.resourcepack.adapter.PaperConfigurationAdapter"

    // Folia and Canvas fork Paper at their own commit, so the API is probed, never the version.
    fun configuration(): ConfigurationAdapter? {
        val event = type("io.papermc.paper.event.connection.configuration.AsyncPlayerConnectionConfigureEvent") ?: return null
        val connection = type("io.papermc.paper.connection.PlayerConfigurationConnection") ?: return null
        val present = has(event, "getConnection") && has(connection, "getAudience") && has(connection, "getProfile") &&
            has(connection, "disconnect", Component::class.java) && has(connection, "isConnected")
        return if (present) {
            Class.forName(
                CONFIGURATION,
                true,
                PackAdapters::class.java.classLoader,
            ).getDeclaredConstructor().newInstance() as ConfigurationAdapter
        } else {
            null
        }
    }

    private fun type(name: String): Class<*>? = try {
        Class.forName(name, false, PackAdapters::class.java.classLoader)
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
