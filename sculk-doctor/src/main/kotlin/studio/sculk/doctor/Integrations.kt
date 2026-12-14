package studio.sculk.doctor

/**
 * Each integration module and the plugins that satisfy it, by the names the plugins register under.
 * Names match without case, because Velocity ids are lower case.
 */
internal object Integrations {
    class Integration(val module: String, val plugins: List<String>, val packetBackend: Boolean = false)

    /** Packet backends in the order Sculk prefers them. */
    val PACKET_BACKENDS: List<Integration> = listOf(
        Integration("sculk-packets-packetevents", listOf("packetevents"), packetBackend = true),
        Integration("sculk-packets-protocollib", listOf("ProtocolLib"), packetBackend = true),
    )

    val ALL: List<Integration> = listOf(
        Integration("sculk-luckperms", listOf("LuckPerms")),
        Integration("sculk-vault", listOf("VaultUnlocked", "Vault")),
        Integration("sculk-placeholderapi", listOf("PlaceholderAPI")),
        Integration("sculk-miniplaceholders", listOf("MiniPlaceholders")),
        Integration("sculk-floodgate", listOf("floodgate")),
        Integration("sculk-prompts-floodgate", listOf("floodgate")),
        Integration("sculk-nexo", listOf("Nexo")),
        Integration("sculk-oraxen", listOf("Oraxen")),
        Integration("sculk-itemsadder", listOf("ItemsAdder")),
        Integration("sculk-craftengine", listOf("CraftEngine")),
        Integration("sculk-spark", listOf("spark")),
        Integration("sculk-worldedit", listOf("WorldEdit", "FastAsyncWorldEdit")),
        Integration("sculk-viaversion", listOf("ViaVersion")),
        Integration("sculk-votifier-paper", listOf("Votifier", "VotifierPlus")),
        Integration("sculk-votifier-velocity", listOf("nuvotifier")),
    ) + PACKET_BACKENDS

    /** The first installed plugin that satisfies [integration], preferring an enabled one. */
    fun installed(integration: Integration, plugins: List<InstalledPlugin>): InstalledPlugin? {
        val matches = plugins.filter { plugin -> integration.plugins.any { it.equals(plugin.name, ignoreCase = true) } }
        return matches.firstOrNull { it.enabled } ?: matches.firstOrNull()
    }
}
