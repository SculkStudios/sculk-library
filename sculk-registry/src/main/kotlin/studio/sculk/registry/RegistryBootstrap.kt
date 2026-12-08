package studio.sculk.registry

import io.papermc.paper.plugin.bootstrap.BootstrapContext
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents
import io.papermc.paper.registry.RegistryBuilder
import io.papermc.paper.registry.RegistryKey
import io.papermc.paper.registry.TypedKey
import io.papermc.paper.registry.event.RegistryEventProvider
import io.papermc.paper.registry.event.RegistryEvents
import io.papermc.paper.registry.event.WritableRegistry
import io.papermc.paper.registry.event.type.RegistryEntryAddEventType
import io.papermc.paper.registry.tag.Tag
import io.papermc.paper.registry.tag.TagKey
import net.kyori.adventure.key.Key
import org.bukkit.Keyed
import studio.sculk.annotation.SculkInternal
import studio.sculk.annotation.SculkStable
import java.lang.reflect.Method
import java.net.URI

/** The registry event that differs across Paper versions. */
@SculkInternal
public interface ComposeAdapter {
    /** Runs [action] when [registry] is composed during bootstrap, with the registry and its tags. */
    public fun <T : Any, B : RegistryBuilder<T>> compose(
        context: BootstrapContext,
        registry: RegistryKey<T>,
        action: (WritableRegistry<T, B>, ComposeTags) -> Unit,
    )
}

/** The tags of any registry, as the compose event hands them out for entries that refer to a tag. */
@SculkInternal
public interface ComposeTags {
    /** The tag [key], created empty when no datapack defines it. */
    public fun <V : Keyed> tag(key: TagKey<V>): Tag<V>
}

/**
 * Finds a registry's events by its key. Paper 26.4 deprecated the per-registry `RegistryEvents`
 * fields for `RegistryEvents.compose(key)` and `entryAdd(key)`; up to 26.3 only the fields exist,
 * and a field exists only where its registry accepts entries.
 */
@SculkInternal
public object RegistryEventLookup {
    private val providers: Map<RegistryKey<*>, RegistryEventProvider<*, *>> by lazy {
        RegistryEvents::class.java.fields
            .mapNotNull { field -> field.get(null) as? RegistryEventProvider<*, *> }
            .associateBy { it.registryKey() }
    }

    private val entryAddByKey: Method? by lazy {
        runCatching { RegistryEvents::class.java.getMethod("entryAdd", RegistryKey::class.java) }.getOrNull()
    }

    /** The static `RegistryEvents.compose(RegistryKey)` of Paper 26.4 and later, or null on older servers. */
    public val composeByKey: Method? by lazy {
        runCatching { RegistryEvents::class.java.getMethod("compose", RegistryKey::class.java) }.getOrNull()
    }

    /** Whether this server's [registry] accepts new and changed entries during bootstrap. */
    public fun isWritable(registry: RegistryKey<*>): Boolean = registry in providers

    /** The event provider of [registry]; throws [IllegalArgumentException] when this server's registry accepts no entries. */
    public fun <T : Any, B : RegistryBuilder<T>> provider(registry: RegistryKey<T>): RegistryEventProvider<T, B> {
        val provider = requireNotNull(providers[registry]) { "the ${registry.key().asString()} registry accepts no entries on this server" }
        // Paper creates each provider for its own registry, typed by the entry and its builder.
        @Suppress("UNCHECKED_CAST")
        return provider as RegistryEventProvider<T, B>
    }

    internal fun <T : Any, B : RegistryBuilder<T>> entryAdd(registry: RegistryKey<T>): RegistryEntryAddEventType<T, B> {
        val byKey = entryAddByKey ?: return provider<T, B>(registry).entryAdd()
        require(isWritable(registry)) { "the ${registry.key().asString()} registry accepts no entries on this server" }
        // Paper's entry-add event for a registry key is typed by that registry.
        @Suppress("UNCHECKED_CAST")
        return byKey.invoke(null, registry) as RegistryEntryAddEventType<T, B>
    }
}

internal object RegistryAdapters {
    private const val MODERN_ADAPTER = "studio.sculk.registry.adapter.ComposeEventAdapter"

    // RegistryFreezeEvent (1.21.4) became RegistryComposeEvent (1.21.11); the provider's methods say
    // which this server has. The compose adapter is compiled against the newest anchor.
    val compose: ComposeAdapter by lazy {
        val modern = RegistryEventProvider::class.java.methods.any { it.name == "compose" && it.parameterCount == 0 }
        if (modern) {
            Class.forName(
                MODERN_ADAPTER,
                true,
                RegistryAdapters::class.java.classLoader,
            ).getDeclaredConstructor().newInstance() as ComposeAdapter
        } else {
            FreezeEventAdapter()
        }
    }
}

/**
 * Runs [compose] once [registry] is ready for new entries, the point Paper calls freezing on
 * 1.21.4 and composing from 1.21.11. Which registries accept entries depends on the server; this
 * throws [IllegalArgumentException] for one that does not, so check [isWritableRegistry] first for a
 * registry newer than the oldest server the plugin supports. [B] is the registry's builder type,
 * which a [RegistryKey] does not carry on every supported server, so it is named at the call.
 *
 * This and the other bootstrap functions register lifecycle handlers, so they are called from a
 * `PluginBootstrap`, before the registries freeze:
 *
 * ```kotlin
 * class ShopBootstrap : PluginBootstrap {
 *     override fun bootstrap(context: BootstrapContext) {
 *         context.composeRegistry<Enchantment, EnchantmentRegistryEntry.Builder>(RegistryKey.ENCHANTMENT) { registry ->
 *             registry.register(TypedKey.create(RegistryKey.ENCHANTMENT, Key.key("shop:lifesteal"))) { builder -> ... }
 *         }
 *         context.discoverDatapack(javaClass.classLoader, "datapack", "shop")
 *     }
 * }
 * ```
 */
@SculkStable
public fun <T : Any, B : RegistryBuilder<T>> BootstrapContext.composeRegistry(
    registry: RegistryKey<T>,
    compose: (WritableRegistry<T, B>) -> Unit,
) {
    RegistryAdapters.compose.compose<T, B>(this, registry) { writable, _ -> compose(writable) }
}

/**
 * Runs [modify] on the builder of each entry in [keys] as [registry] adds it, vanilla entries
 * included. Throws [IllegalArgumentException] where the registry accepts no changes, as [composeRegistry] does.
 */
@SculkStable
public fun <T : Any, B : RegistryBuilder<T>> BootstrapContext.modifyEntries(
    registry: RegistryKey<T>,
    keys: Collection<TypedKey<T>>,
    modify: (key: TypedKey<T>, builder: B) -> Unit,
) {
    require(keys.isNotEmpty()) { "name at least one entry to modify" }
    val wanted = keys.toSet()
    val entryAdd = RegistryEventLookup.entryAdd<T, B>(registry)
    lifecycleManager.registerEventHandler(
        entryAdd.newHandler { event -> if (event.key() in wanted) modify(event.key(), event.builder()) },
    )
}

/** Whether this server's [registry] accepts new and changed entries from a plugin bootstrap. */
@SculkStable
public fun isWritableRegistry(registry: RegistryKey<*>): Boolean = RegistryEventLookup.isWritable(registry)

/**
 * Adds the datapack in the directory [resource] of the plugin jar as `<plugin>/[id]`, so its data
 * (tags, loot tables, advancements, dimension types) loads with the server's own. Throws
 * [IllegalArgumentException] when [resource] has no `pack.mcmeta` in the jar.
 */
@SculkStable
public fun BootstrapContext.discoverDatapack(classLoader: ClassLoader, resource: String, id: String) {
    require(Key.parseableValue(id)) { "datapack id '$id' must be lower-case letters, digits, '_', '-', '.' or '/'" }
    val folder = resource.trim('/')
    // Jars need not contain directory entries, so the pack is found through its pack.mcmeta.
    val meta = requireNotNull(classLoader.getResource("$folder/pack.mcmeta")) { "no $folder/pack.mcmeta in the plugin jar" }
    val uri = URI(meta.toString().removeSuffix("/pack.mcmeta"))
    lifecycleManager.registerEventHandler(LifecycleEvents.DATAPACK_DISCOVERY) { event -> event.registrar().discoverPack(uri, id) }
}
