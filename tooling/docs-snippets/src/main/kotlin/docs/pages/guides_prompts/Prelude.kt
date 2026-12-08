// runCurrent in the test example is experimental coroutines API, a warning in a plugin's own tests.
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package docs.pages.guides_prompts

import docs.given.unreachable
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.item.ItemSpec
import studio.sculk.paper.ClickCallbacks
import studio.sculk.prompt.testing.FakePrompts
import studio.sculk.prompt.text
import studio.sculk.task.Answer
import studio.sculk.text.ChatPages
import studio.sculk.text.Text
import kotlin.time.Duration.Companion.seconds

// What the guide's prose says a plugin already holds: its text renderer and its own data.
val text: Text get() = unreachable()

data class TownBiome(val displayName: String, val icon: ItemSpec)

val biomes: List<TownBiome> get() = unreachable()

interface Towns {
    fun exists(name: String): Boolean

    fun found(player: Player, name: String, biome: TownBiome)
}

val towns: Towns get() = unreachable()

data class Warp(val name: String)

interface Warps {
    fun all(): List<Warp>
}

val warps: Warps get() = unreachable()
