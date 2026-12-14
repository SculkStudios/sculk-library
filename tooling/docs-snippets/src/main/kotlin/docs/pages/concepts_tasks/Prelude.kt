package docs.pages.concepts_tasks

import docs.given.unreachable
import org.bukkit.entity.Player
import studio.sculk.annotation.SculkExperimental
import studio.sculk.state.Cooldowns
import studio.sculk.text.send
import java.util.UUID
import kotlin.time.Duration.Companion.minutes

/** A player's status line. */
fun status(player: Player): net.kyori.adventure.text.Component = unreachable()

/** What the kit command hands out. */
fun giveKit(player: Player): Unit = unreachable()
