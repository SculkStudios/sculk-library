package docs.pages.guides_scenes

import docs.given.unreachable
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.assertEquals
import studio.sculk.*
import studio.sculk.item.item
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.scene.*
import studio.sculk.scene.packets.packetSceneTexts
import studio.sculk.scene.testing.FakeScenes

internal val placeholders: PlaceholderRegistry get() = unreachable()
internal val scenes: Scenes get() = unreachable()
internal val board: SceneSpec get() = unreachable()
internal val welcome: SceneSpec get() = unreachable()
internal val hologram: Scene get() = unreachable()
internal val anchor: Anchor get() = unreachable()
internal val spawnLocation: Location get() = unreachable()
internal val vault: Location get() = unreachable()
internal val lobby: Location get() = unreachable()
internal val spot: Location get() = unreachable()
internal val owner: Player get() = unreachable()
internal val partner: Player get() = unreachable()
internal val friend: Player get() = unreachable()
internal val host: Player get() = unreachable()
internal val guest: Player get() = unreachable()
internal val plain: PlainTextComponentSerializer get() = PlainTextComponentSerializer.plainText()

/** The plugin's own reward service. */
internal class Rewards {
    fun claim(player: Player): Unit = unreachable()
}

internal val rewards: Rewards get() = unreachable()
internal val claims: Rewards get() = unreachable()

/** The plugin's own settings, read from its config file. */
internal class SceneSettings(val rewards: SceneConfig)

internal val settings: SceneSettings get() = unreachable()

/** The plugin under test: `showLeaderboard` spawns a scene whose `top` node names the leader. */
internal class LeaderboardPlugin {
    fun showLeaderboard(scenes: Scenes): Unit = unreachable()
}

internal val plugin: LeaderboardPlugin get() = unreachable()
