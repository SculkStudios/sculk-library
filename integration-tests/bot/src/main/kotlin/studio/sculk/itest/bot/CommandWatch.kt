package studio.sculk.itest.bot

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.geysermc.mcprotocollib.protocol.data.game.command.CommandNode
import org.geysermc.mcprotocollib.protocol.data.game.command.CommandType
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundCommandSuggestionsPacket
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundCommandsPacket

/** What the client learns about commands: the tree the server sends, and its answers to completion requests. */
object CommandWatch {
    private val plain = PlainTextComponentSerializer.plainText()
    private const val DEPTH = 4

    /**
     * `SUGGESTIONS id start length text=tooltip...`: each completion with its tooltip as plain text,
     * empty when it has none.
     */
    fun suggestions(packet: ClientboundCommandSuggestionsPacket): List<String> =
        listOf(packet.transactionId.toString(), packet.start.toString(), packet.length.toString()) +
            packet.matches.mapIndexed { index, match -> "$match=" + (packet.tooltips.getOrNull(index)?.let(plain::serialize) ?: "") }

    /**
     * `TREE path...`: every path, up to four nodes deep, below root commands named `itest-...`,
     * a literal as its word and an argument as `<name:parser>`, so a suite can see which words the
     * client validates itself.
     */
    fun tree(packet: ClientboundCommandsPacket): List<String> {
        val nodes = packet.nodes
        val paths = mutableListOf<String>()
        fun visit(index: Int, path: String, depth: Int) {
            val node = nodes[index]
            val here = "$path ${label(node)}".trim()
            paths += here
            if (depth < DEPTH) node.childIndices.forEach { visit(it, here, depth + 1) }
        }
        nodes[rootIndex(packet)].childIndices
            .filter { nodes[it].name?.startsWith("itest-") == true }
            .forEach { visit(it, "", 1) }
        return paths
    }

    /**
     * `RESTRICTED name...`: the root `itest-...` commands the server marks restricted, which a client
     * confirms with its player before running one from a clicked chat message.
     */
    fun restricted(packet: ClientboundCommandsPacket): List<String> {
        val nodes = packet.nodes
        return nodes[rootIndex(packet)].childIndices.map { nodes[it] }
            .filter { it.name?.startsWith("itest-") == true && it.isAllowsRestricted }
            .map { it.name.orEmpty() }
    }

    // MCProtocolLib 26.4 renamed getFirstNodeIndex to getRootIndex; the preview client compiles these sources against it.
    private fun rootIndex(packet: ClientboundCommandsPacket): Int {
        val type = packet.javaClass
        val getter = runCatching { type.getMethod("getRootIndex") }.getOrElse { type.getMethod("getFirstNodeIndex") }
        return getter.invoke(packet) as Int
    }

    private fun label(node: CommandNode): String = when (node.type) {
        CommandType.ARGUMENT -> "<${node.name}:${node.parser?.name?.lowercase()}>"
        else -> node.name.orEmpty()
    }
}
