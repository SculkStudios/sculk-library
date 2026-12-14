package studio.sculk.profile.paper

import kotlinx.coroutines.withContext
import org.bukkit.Server
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.ExecutionContext
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.requireSameOption
import studio.sculk.paper.service
import studio.sculk.profile.MojangProfile
import studio.sculk.profile.ProfileIndex
import studio.sculk.profile.ProfileSettings
import studio.sculk.profile.Profiles
import studio.sculk.profile.SkinTextures
import java.util.UUID

/**
 * The plugin's [Profiles]: lookups answered from the players this server knows before Mojang is asked,
 * created on first use, owned by the plugin scope and the same instance on every call. Pass the same
 * [settings] on every call, or none after the first. Call from any thread.
 */
@SculkExperimental
public fun Profiles(runtime: PaperRuntime, settings: ProfileSettings? = null): Profiles {
    val opened = runtime.service(OpenedProfiles::class) {
        val chosen = settings ?: ProfileSettings()
        OpenedProfiles(chosen, Profiles.open(runtime.scope, chosen, runtime.profileIndex()))
    }
    requireSameOption("Profiles", "settings", settings, opened.settings)
    return opened.profiles
}

/**
 * The players this server knows, as a [ProfileIndex]: names and UUIDs from the players online and the
 * server's user cache (`usercache.json`), and skin textures from the players online. On a server behind a
 * proxy or in offline mode these are the UUIDs the server gives its players. Lookups run in
 * `ExecutionContext.Async`, never on a tick thread, and never reach the network.
 */
@SculkExperimental
public fun PaperRuntime.profileIndex(): ProfileIndex = service(PaperProfileIndex::class) { PaperProfileIndex(this) }

private class OpenedProfiles(val settings: ProfileSettings, val profiles: Profiles)

private class PaperProfileIndex(private val runtime: PaperRuntime) : ProfileIndex {
    private val server: Server get() = runtime.plugin.server

    private suspend fun <T> offThread(block: () -> T): T =
        withContext(runtime.scope.execution.dispatcher(ExecutionContext.Async)) { block() }

    // Paper checks the players online, then the user cache; it never asks Mojang.
    override suspend fun findId(name: String): UUID? = offThread { server.getOfflinePlayerIfCached(name)?.uniqueId }

    // An offline player's name may come from its data file, so this stays off the tick threads.
    override suspend fun findName(id: UUID): String? = offThread { server.getPlayer(id)?.name ?: server.getOfflinePlayer(id).name }

    override suspend fun findProfile(id: UUID): MojangProfile? = offThread {
        val player = server.getPlayer(id) ?: return@offThread null
        val textures = player.playerProfile.properties.firstOrNull { it.name == "textures" } ?: return@offThread null
        MojangProfile(player.uniqueId, player.name, SkinTextures(textures.value, textures.signature))
    }

    override fun toString(): String = "PaperProfileIndex(${runtime.plugin.name})"
}
