package studio.sculk.inventory.adapter

import io.papermc.paper.event.packet.UncheckedSignChangeEvent
import io.papermc.paper.math.Position
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Sign
import org.bukkit.block.sign.Side
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.plugin.Plugin
import studio.sculk.annotation.SculkInternal
import studio.sculk.inventory.SignAdapter

/** Client-only signs through Paper's virtual sign editor (newer than Paper 1.21.4). Not API. */
@SculkInternal
public class PaperSignAdapter : SignAdapter {
    override fun open(player: Player, lines: List<String>): Location {
        val at = player.location.toBlockLocation()
        // The client closes the editor once the sign is out of reach, so it goes just under the player's feet.
        at.y = (at.blockY - DEPTH).coerceAtLeast(player.world.minHeight).toDouble()
        val data = Material.OAK_SIGN.createBlockData()
        player.sendBlockChange(at, data)
        val sign = data.createBlockState() as Sign
        lines.forEachIndexed { index, line -> sign.getSide(Side.FRONT).line(index, Component.text(line)) }
        player.sendBlockUpdate(at, sign)
        player.openVirtualSign(Position.block(at), Side.FRONT)
        return at
    }

    override fun restore(plugin: Plugin, player: Player, at: Location) {
        // The real block is read on the thread that owns its region, which on Folia is not the player's.
        Bukkit.getRegionScheduler().execute(plugin, at) {
            if (player.isOnline) player.sendBlockChange(at, at.block.blockData)
        }
    }

    override fun listener(edited: (player: Player, x: Int, y: Int, z: Int, lines: List<String>) -> Boolean): Listener = object : Listener {
        @EventHandler(priority = EventPriority.LOWEST)
        fun onEdit(event: UncheckedSignChangeEvent) {
            val at = event.editedBlockPosition
            val lines = event.lines().map(PlainTextComponentSerializer.plainText()::serialize)
            if (edited(event.player, at.blockX(), at.blockY(), at.blockZ(), lines)) event.isCancelled = true
        }
    }

    private companion object {
        const val DEPTH = 3
    }
}
