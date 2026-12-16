package studio.sculk.tooling

import studio.sculk.annotation.SculkInternal

/**
 * An API that a server, a proxy or another plugin provides at run time, which a plugin must never shade.
 * [module] is a name prefix that narrows a [group] which also publishes ordinary libraries; [packages] are slash-separated class
 * path prefixes that find an unrelocated copy inside a jar.
 */
@SculkInternal
public data class ProvidedApi(val owner: String, val group: String, val module: String?, val packages: List<String>, val reason: Reason) {
    /** Why shading it is refused (LICENSING.md). */
    @SculkInternal
    public enum class Reason(public val explanation: String) {
        SERVER("the server or proxy provides it; a second copy breaks type identity"),
        PLUGIN("the plugin that owns it provides it at run time; a second copy breaks type identity"),
        GPL("it is GPL-licensed; shading it makes the plugin jar a GPL-governed work"),
        NO_REDISTRIBUTION("its licence does not allow redistribution"),
    }

    /** Whether the `group:module` coordinates belong to this API. */
    public fun matches(group: String, module: String): Boolean =
        matchesGroup(group) && (this.module == null || module.startsWith(this.module))
}

internal fun ProvidedApi.matchesGroup(candidate: String): Boolean = candidate == group || candidate.startsWith("$group.")

/** The APIs no plugin may shade: the list in LICENSING.md, plus the platform APIs. */
@SculkInternal
public object ProvidedApis {
    public val ALL: List<ProvidedApi> = listOf(
        server("Paper", "io.papermc.paper", "io/papermc/paper/", "com/destroystokyo/paper/"),
        server("Bukkit", "org.bukkit", "org/bukkit/"),
        server("Spigot", "org.spigotmc", "org/spigotmc/"),
        server("Canvas", "io.canvasmc", "io/canvasmc/"),
        server("Velocity", "com.velocitypowered", "com/velocitypowered/api/"),
        server("Adventure", "net.kyori", "net/kyori/adventure/"),
        server("BungeeCord chat", "net.md-5", "net/md_5/bungee/api/chat/"),
        gpl("PacketEvents", "com.github.retrooper", "com/github/retrooper/packetevents/", "io/github/retrooper/packetevents/"),
        gpl("ProtocolLib", "net.dmulloy2", "com/comphenix/protocol/"),
        gpl("WorldEdit", "com.sk89q.worldedit", "com/sk89q/worldedit/"),
        gpl("FastAsyncWorldEdit", "com.fastasyncworldedit", "com/fastasyncworldedit/"),
        gpl("PlaceholderAPI", "me.clip", "me/clip/placeholderapi/"),
        gpl("NuVotifier", "com.github.NuVotifier", "com/vexsoftware/votifier/"),
        ProvidedApi("CraftEngine", "net.momirealms", "craft-engine", listOf("net/momirealms/craftengine/"), ProvidedApi.Reason.GPL),
        plugin("ViaVersion", "com.viaversion", null, "com/viaversion/viaversion/api/"),
        plugin("spark", "me.lucko", "spark-api", "me/lucko/spark/api/"),
        plugin("Vault and VaultUnlocked", "net.milkbowl.vault", null, "net/milkbowl/vault/", "net/milkbowl/vault2/"),
        plugin("LuckPerms", "net.luckperms", null, "net/luckperms/api/"),
        plugin("MiniPlaceholders", "io.github.miniplaceholders", null, "io/github/miniplaceholders/api/"),
        plugin("Floodgate", "org.geysermc.floodgate", null, "org/geysermc/floodgate/api/"),
        plugin("Geyser", "org.geysermc.geyser", null, "org/geysermc/geyser/api/", "org/geysermc/cumulus/"),
        plugin("ItemsAdder", "beer.devs", null, "dev/lone/itemsadder/api/"),
        ProvidedApi("Oraxen", "io.th0rgal", null, listOf("io/th0rgal/oraxen/"), ProvidedApi.Reason.NO_REDISTRIBUTION),
        ProvidedApi("Nexo", "com.nexomc", null, listOf("com/nexomc/nexo/"), ProvidedApi.Reason.NO_REDISTRIBUTION),
    )

    /** The API the coordinates belong to, or null when they belong to none. */
    public fun of(group: String, module: String): ProvidedApi? = ALL.firstOrNull { it.matches(group, module) }

    /** The API whose classes live at the jar path, or null when none does. */
    public fun ofPath(path: String): ProvidedApi? = ALL.firstOrNull { api -> api.packages.any(path::startsWith) }

    /** Whether a server or proxy, rather than a plugin, provides the group. */
    public fun isServerGroup(group: String): Boolean = ALL.any { it.reason == ProvidedApi.Reason.SERVER && it.matchesGroup(group) }

    private fun server(owner: String, group: String, vararg packages: String) =
        ProvidedApi(owner, group, null, packages.toList(), ProvidedApi.Reason.SERVER)

    private fun gpl(owner: String, group: String, vararg packages: String) =
        ProvidedApi(owner, group, null, packages.toList(), ProvidedApi.Reason.GPL)

    private fun plugin(owner: String, group: String, module: String?, vararg packages: String) =
        ProvidedApi(owner, group, module, packages.toList(), ProvidedApi.Reason.PLUGIN)
}
