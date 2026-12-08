@file:OptIn(SculkExperimental::class)

package studio.sculk.registry

import io.papermc.paper.registry.RegistryAccess
import io.papermc.paper.registry.RegistryKey
import io.papermc.paper.registry.TypedKey
import io.papermc.paper.registry.tag.TagKey
import net.kyori.adventure.key.Key
import org.bukkit.Keyed
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.flatMap
import java.util.concurrent.ConcurrentHashMap

/**
 * Reads the server's registries by key, for keys that come from configuration or commands and so
 * may not exist. Any thread once the server has started. A registry's entries do not change after
 * bootstrap, but its tags do on a datapack reload, so what [tag] returned must be read again after one.
 */
@SculkStable
public object Registries {
    /**
     * The entry [key] of [registry], following [aliases] when the key was renamed on another
     * supported version: `minecraft:chain` finds `minecraft:iron_chain` on 26.3 and the reverse on
     * 1.21.4. Otherwise [SculkFailure.InvalidInput] naming what was asked for, with a hint when the
     * key was split or removed.
     */
    public fun <T : Keyed> get(registry: RegistryKey<T>, key: Key): SculkResult<T> {
        val entries = RegistryAccess.registryAccess().getRegistry(registry)
        entries.get(key)?.let { return SculkResult.success(it) }
        val name = registry.key()
        val candidates = RegistryAliases.candidates(name, key)
        val found = candidates.filter { entries.get(it) != null }
        found.singleOrNull()?.let { only -> return SculkResult.success(checkNotNull(entries.get(only))) }
        return when {
            found.size > 1 -> SculkFailure.InvalidInput(
                name.asString(),
                "one of ${found.joinToString { it.asString() }}",
                key.asString(),
                hint = "${key.asString()} was split; name the entry you mean.",
            )

            RegistryAliases.removed(name, key) ->
                SculkFailure.InvalidInput(
                    name.asString(),
                    "a registered entry",
                    key.asString(),
                    hint = "${key.asString()} was removed from Minecraft.",
                )

            key.namespace() != Key.MINECRAFT_NAMESPACE -> SculkFailure.InvalidInput(
                name.asString(),
                "a registered entry",
                key.asString(),
                hint = "Plugins add entries from a PluginBootstrap, which only a paper-plugin.yml plugin has; " +
                    "check that the plugin adding ${key.asString()} registered it there.",
            )

            else -> SculkFailure.InvalidInput(
                name.asString(),
                "a registered entry",
                key.asString(),
                hint = UnknownEntry(name, key.asString(), names(registry).closest(key.asString())).hint,
            )
        }
    }

    /**
     * The entry [text] names as people type it: a key, a bare `minecraft` path, any case, spaces or
     * dashes for underscores, a Bukkit constant (`DIAMOND_SWORD`, `ENTITY_EXPERIENCE_ORB_PICKUP`) or
     * an old Bukkit name (`INCREASE_DAMAGE`, `GENERIC_MAX_HEALTH`, `REDSTONE`). An [UnknownEntry] with
     * the closest names when nothing matches; see [RegistryNames.resolve] for the order tried.
     */
    @SculkExperimental
    public fun <T : Keyed> parse(registry: RegistryKey<T>, text: String): SculkResult<T> =
        names(registry).resolve(text).flatMap { get(registry, it) }

    /** Up to [limit] keys of [registry] that start with [prefix], for tab completion; see [RegistryNames.suggest]. */
    @SculkExperimental
    public fun suggest(registry: RegistryKey<*>, prefix: String, limit: Int = RegistryNames.DEFAULT_SUGGESTIONS): List<Key> =
        names(registry).suggest(prefix, limit)

    /**
     * The names of every entry of [registry] on the running server, read on the first call and kept,
     * since entries do not change after bootstrap; so the first call comes once the server has started.
     */
    @SculkExperimental
    public fun names(registry: RegistryKey<*>): RegistryNames = names.computeIfAbsent(registry) {
        // Only keys are read, which every registry entry has.
        @Suppress("UNCHECKED_CAST")
        val entries = RegistryAccess.registryAccess().getRegistry(registry as RegistryKey<Keyed>)
        RegistryNames.of(registry.key(), entries.map { it.key() })
    }

    private val names = ConcurrentHashMap<RegistryKey<*>, RegistryNames>()

    /** Every entry tagged [tag] in [registry], or [SculkFailure.InvalidInput] when no such tag exists. */
    public fun <T : Keyed> tag(registry: RegistryKey<T>, tag: Key): SculkResult<Set<T>> {
        val entries = RegistryAccess.registryAccess().getRegistry(registry)
        val tagKey = TagKey.create(registry, tag)
        if (!entries.hasTag(tagKey)) return SculkFailure.InvalidInput(registry.key().asString(), "a registered tag", "#${tag.asString()}")
        return SculkResult.success(entries.getTag(tagKey).values().mapNotNullTo(LinkedHashSet()) { entries.get(it.key()) })
    }

    /**
     * Whether the entry [entry] of [registry] is in the tag [tag], read live, so a datapack reload is
     * seen. [SculkFailure.InvalidInput] when the tag or the entry does not exist.
     */
    @SculkExperimental
    public fun <T : Keyed> isTagged(registry: RegistryKey<T>, tag: Key, entry: Key): SculkResult<Boolean> {
        val entries = RegistryAccess.registryAccess().getRegistry(registry)
        val tagKey = TagKey.create(registry, tag)
        if (!entries.hasTag(tagKey)) return SculkFailure.InvalidInput(registry.key().asString(), "a registered tag", "#${tag.asString()}")
        val found = when (val result = get(registry, entry)) {
            is SculkResult.Success -> result.value
            else -> return result as SculkFailure
        }
        return SculkResult.success(entries.getTag(tagKey).contains(TypedKey.create(registry, found.key())))
    }

    /** Every rename and removal within the supported Minecraft range that lookups follow. */
    public val aliases: List<RegistryAlias> get() = RegistryAliases.all
}
