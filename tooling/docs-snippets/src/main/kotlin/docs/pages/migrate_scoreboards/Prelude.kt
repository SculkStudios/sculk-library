package docs.pages.migrate_scoreboards

import docs.given.unreachable
import org.bukkit.Bukkit
import org.bukkit.Statistic
import org.bukkit.entity.Player
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import studio.sculk.event.listen
import studio.sculk.fold
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.placeholder.Refresh
import studio.sculk.presentation.HudLayout
import studio.sculk.presentation.Huds
import studio.sculk.presentation.PlayerHud
import studio.sculk.presentation.Update
import studio.sculk.presentation.hud
import studio.sculk.presentation.packets.packetBoards

internal val placeholders: PlaceholderRegistry get() = unreachable()
internal val huds: Huds get() = unreachable()
internal val layout: HudLayout get() = unreachable()
