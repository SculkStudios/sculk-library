package docs.pages.guides_leaderboards

import docs.given.unreachable
import org.bukkit.Location
import studio.sculk.data.Database
import studio.sculk.leaderboard.Leaderboard
import studio.sculk.leaderboard.LeaderboardPlaceholders
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.scene.Scenes
import java.util.UUID

internal val database: Database get() = unreachable()
internal val kills: Leaderboard<UUID> get() = unreachable()
internal val parkour: Leaderboard<UUID> get() = unreachable()
internal val seconds: Double get() = unreachable()
internal val placeholders: PlaceholderRegistry get() = unreachable()
internal val tags: LeaderboardPlaceholders get() = unreachable()
internal val scenes: Scenes get() = unreachable()
internal val spawnLocation: Location get() = unreachable()
