package studio.sculk.effect.adapter

import net.kyori.adventure.key.Key
import org.bukkit.entity.Player
import studio.sculk.effect.PostEffectAdapter

/** Paper 26.3 and later: a player's post effects through `Player.postEffects`. Instantiated by name only. */
internal class PaperPostEffectAdapter : PostEffectAdapter {
    // Minecraft marks the list changed and sends it on the player's next tick; no update() is needed.
    override fun add(player: Player, effect: Key): Boolean = player.postEffects().add(effect)

    override fun remove(player: Player, effect: Key): Boolean = player.postEffects().remove(effect)
}
