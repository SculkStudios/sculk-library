package studio.sculk.advancement

import net.kyori.adventure.key.Key
import org.bukkit.NamespacedKey
import org.bukkit.Server
import org.bukkit.advancement.Advancement
import org.bukkit.advancement.AdvancementProgress
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.WrongContextException
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.service
import java.util.UUID

/**
 * Grants and revokes advancements for players: those of [registerAdvancements], and any other the
 * server has. `Advancements(runtime)` works on a server; `FakeAdvancements` in the `testing` package in
 * tests. Every call runs on the player's thread (`Entity` context in THREADING.md), as changing an
 * advancement sends the player its new progress.
 */
@SculkExperimental
public interface Advancements {
    /**
     * Completes [key] for [player], awarding every criterion it still lacks, which shows its toast
     * and announcement once. True when it was not done before. [SculkFailure.InvalidInput] when the
     * player is not online or the server has no advancement [key].
     */
    public fun grant(player: UUID, key: Key): SculkResult<Boolean>

    /** Takes [key] back from [player], every awarded criterion revoked. True when it was done before. Fails as [grant]. */
    public fun revoke(player: UUID, key: Key): SculkResult<Boolean>

    /** Whether [player] has completed [key]. Fails as [grant]. */
    public fun isDone(player: UUID, key: Key): SculkResult<Boolean>
}

/** The [Advancements] of [runtime]'s plugin: made on the first call, the same instance on every later one. */
@SculkExperimental
public fun Advancements(runtime: PaperRuntime): Advancements =
    runtime.service(PaperAdvancements::class) { PaperAdvancements(runtime.plugin.server) }

/** [Advancements] on Paper, Folia and Canvas through the Bukkit advancement API. */
internal class PaperAdvancements(private val server: Server) : Advancements {
    override fun grant(player: UUID, key: Key): SculkResult<Boolean> = withProgress(player, key) { progress ->
        val was = progress.isDone
        progress.remainingCriteria.toList().forEach(progress::awardCriteria)
        !was && progress.isDone
    }

    override fun revoke(player: UUID, key: Key): SculkResult<Boolean> = withProgress(player, key) { progress ->
        val was = progress.isDone
        progress.awardedCriteria.toList().forEach(progress::revokeCriteria)
        was
    }

    override fun isDone(player: UUID, key: Key): SculkResult<Boolean> = withProgress(player, key) { it.isDone }

    private fun withProgress(player: UUID, key: Key, action: (AdvancementProgress) -> Boolean): SculkResult<Boolean> {
        val online = server.getPlayer(player) ?: return SculkFailure.InvalidInput("player", "an online player", player.toString())
        if (!server.isOwnedByCurrentRegion(
                online,
            )
        ) {
            throw WrongContextException("Changing ${online.name}'s advancements", "the player's own thread")
        }
        val advancement = find(key) ?: return SculkFailure.InvalidInput(
            "advancement",
            "a loaded advancement",
            key.asString(),
            hint = "Plugins add advancements with registerAdvancements from a PluginBootstrap, which only a paper-plugin.yml plugin has.",
        )
        return SculkResult.success(action(online.getAdvancementProgress(advancement)))
    }

    private fun find(key: Key): Advancement? = server.getAdvancement(NamespacedKey(key.namespace(), key.value()))
}
