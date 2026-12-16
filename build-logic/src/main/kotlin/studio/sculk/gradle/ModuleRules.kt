package studio.sculk.gradle

/**
 * Which packages a module may not reach, derived from its name. This is the executable form of the
 * rules table in MODULES.md; a module in neither the neutral set nor an owner list is a platform module.
 */
internal object ModuleRules {
    // Brigadier is reached only through the copy each platform API ships: Paper's com.mojang:brigadier
    // and Velocity's velocity-brigadier fork differ, so a neutral module cannot pick one.
    private val PLATFORM = listOf(
        "org.bukkit..",
        "io.papermc..",
        "com.destroystokyo..",
        "com.velocitypowered..",
        "io.canvasmc..",
        "com.mojang.brigadier..",
    )
    private val INTERNALS = listOf(
        "net.minecraft..",
        "com.mojang.authlib..",
        "com.mojang.datafixers..",
        "com.mojang.serialization..",
        "com.mojang.logging..",
        "com.mojang.math..",
        "org.bukkit.craftbukkit..",
    )
    private val SQL_DRIVERS = listOf("org.sqlite..", "com.mysql..", "org.mariadb..", "org.postgresql..")
    private val REFLECTION = listOf("kotlin.reflect.full..", "kotlin.reflect.jvm..")

    private val NEUTRAL = setOf(
        "sculk-core", "sculk-coroutines", "sculk-platform-api", "sculk-testkit",
        "sculk-text", "sculk-placeholders", "sculk-config", "sculk-commands", "sculk-events", "sculk-permissions",
        "sculk-data", "sculk-data-sqlite", "sculk-data-mysql", "sculk-data-mariadb", "sculk-data-postgres",
        "sculk-cache", "sculk-cache-caffeine", "sculk-cache-valkey", "sculk-network", "sculk-network-valkey", "sculk-valkey",
        "sculk-packets-api",
        "sculk-discord", "sculk-discord-jda", "sculk-resourcepack-model", "sculk-web", "sculk-web-ktor", "sculk-doctor", "sculk-connection",
        "sculk-licensing",
        "sculk-updates", "sculk-playerdata", "sculk-profiles", "sculk-leaderboards", "sculk-leaderboards-valkey", "sculk-games",
        "sculk-luckperms", "sculk-miniplaceholders", "sculk-floodgate", "sculk-viaversion", "sculk-spark", "sculk-votifier",
        "sculk-tooling-core", "sculk-gradle-plugin", "sculk-maven-plugin", "sculk-codegen-annotations", "sculk-codegen-ksp",
    )

    // The check catalogue is shared by the Gradle plugin, the Maven plugin and in-game diagnostics, so its
    // module may not reach either build tool.
    private val BUILD_TOOLS = listOf("org.gradle..", "org.apache.maven..")
    private val BUILD_TOOL_FREE = setOf("sculk-tooling-core", "sculk-resourcepack-model")

    /** Third-party packages and the only modules allowed to reference them. */
    private val OWNERS: Map<List<String>, Set<String>> = mapOf(
        listOf("com.github.retrooper..", "io.github.retrooper..") to setOf("sculk-packets-packetevents"),
        listOf("com.comphenix..") to setOf("sculk-packets-protocollib"),
        listOf("net.dv8tion..") to setOf("sculk-discord-jda"),
        listOf("io.ktor..") to setOf("sculk-web-ktor", "sculk-resourcepack-ktor"),
        listOf("net.luckperms..") to setOf("sculk-luckperms"),
        listOf("net.milkbowl..") to setOf("sculk-vault"),
        listOf("me.clip.placeholderapi..") to setOf("sculk-placeholderapi"),
        listOf("io.github.miniplaceholders..") to setOf("sculk-miniplaceholders"),
        listOf("org.geysermc.floodgate..", "org.geysermc.cumulus..") to setOf("sculk-floodgate", "sculk-prompts-floodgate"),
        listOf("com.viaversion..") to setOf("sculk-viaversion"),
        listOf("me.lucko.spark..") to setOf("sculk-spark"),
        listOf("com.vexsoftware..") to setOf("sculk-votifier-paper", "sculk-votifier-velocity"),
        listOf("io.lettuce..") to setOf("sculk-valkey", "sculk-network-valkey", "sculk-cache-valkey", "sculk-leaderboards-valkey"),
    )

    fun forbiddenPackages(module: String): List<String> = buildList {
        if (module in NEUTRAL) addAll(PLATFORM)
        if (module in BUILD_TOOL_FREE) addAll(BUILD_TOOLS)
        if (!module.startsWith("sculk-internals-")) addAll(INTERNALS)
        if (!module.startsWith("sculk-data-")) addAll(SQL_DRIVERS)
        OWNERS.forEach { (packages, owners) -> if (module !in owners) addAll(packages) }
        addAll(REFLECTION)
    }
}
