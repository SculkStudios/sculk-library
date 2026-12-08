@file:OptIn(SculkExperimental::class)

package studio.sculk.registry

import io.papermc.paper.plugin.bootstrap.BootstrapContext
import io.papermc.paper.registry.RegistryKey
import io.papermc.paper.registry.TypedKey
import io.papermc.paper.registry.data.BannerPatternRegistryEntry
import io.papermc.paper.registry.data.DamageTypeRegistryEntry
import io.papermc.paper.registry.data.EnchantmentRegistryEntry
import io.papermc.paper.registry.data.PaintingVariantRegistryEntry
import io.papermc.paper.registry.event.RegistryEvents
import io.papermc.paper.registry.set.RegistryKeySet
import io.papermc.paper.registry.set.RegistrySet
import io.papermc.paper.registry.tag.TagKey
import net.kyori.adventure.key.Key
import org.bukkit.Art
import org.bukkit.JukeboxSong
import org.bukkit.Keyed
import org.bukkit.MusicInstrument
import org.bukkit.block.banner.PatternType
import org.bukkit.damage.DamageType
import org.bukkit.enchantments.Enchantment
import org.bukkit.inventory.meta.trim.TrimMaterial
import org.bukkit.inventory.meta.trim.TrimPattern
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import java.util.concurrent.ConcurrentHashMap

/**
 * Registers [spec] as the enchantment [key] while the server starts. Like every `register...`
 * function here, it is called from a `PluginBootstrap`, which only a `paper-plugin.yml` plugin has:
 * a `plugin.yml` plugin cannot add registry entries, and [Registries.get] tells it so when it looks
 * one up. The entry exists from the first world load on; the returned key finds it then.
 *
 * Fails with [SculkFailure.InvalidInput] for a key in the `minecraft` namespace (change vanilla
 * entries with [modifyEntries]). Throws [IllegalArgumentException] when this plugin already
 * registered [key]. Nothing is checked against the server's other registries at this point: a listed
 * item that does not exist stops the server while it loads, as a datapack's would.
 */
@SculkExperimental
public fun BootstrapContext.registerEnchantment(key: Key, spec: EnchantmentSpec): SculkResult<TypedKey<Enchantment>> =
    RegistryContent.register(this, RegistryKey.ENCHANTMENT, key) { typed ->
        RegistryAdapters.compose.compose<Enchantment, EnchantmentRegistryEntry.Builder>(this, RegistryKey.ENCHANTMENT) { registry, tags ->
            registry.register(typed) { builder ->
                builder.description(spec.description)
                    .supportedItems(RegistryContent.keySet(RegistryKey.ITEM, spec.supportedItems, tags))
                    .maxLevel(spec.maxLevel)
                    .weight(spec.weight)
                    .minimumCost(EnchantmentRegistryEntry.EnchantmentCost.of(spec.minimumCost.base, spec.minimumCost.perLevel))
                    .maximumCost(EnchantmentRegistryEntry.EnchantmentCost.of(spec.maximumCost.base, spec.maximumCost.perLevel))
                    .anvilCost(spec.anvilCost)
                    .activeSlots(spec.slots)
                spec.primaryItems?.let { builder.primaryItems(RegistryContent.keySet(RegistryKey.ITEM, it, tags)) }
                spec.exclusiveWith?.let { builder.exclusiveWith(RegistryContent.keySet(RegistryKey.ENCHANTMENT, it, tags)) }
            }
        }
    }

/** Registers [spec] as the damage type [key]; see [registerEnchantment] for when and how. */
@SculkExperimental
public fun BootstrapContext.registerDamageType(key: Key, spec: DamageTypeSpec): SculkResult<TypedKey<DamageType>> =
    RegistryContent.register(this, RegistryKey.DAMAGE_TYPE, key) { typed ->
        RegistryAdapters.compose.compose<DamageType, DamageTypeRegistryEntry.Builder>(this, RegistryKey.DAMAGE_TYPE) { registry, _ ->
            registry.register(typed) { builder ->
                builder.messageId(spec.messageId).exhaustion(spec.exhaustion).damageScaling(spec.scaling)
                spec.effect?.let(builder::damageEffect)
                spec.deathMessage?.let(builder::deathMessageType)
            }
        }
    }

/**
 * Registers [spec] as the jukebox song [key]; see [registerEnchantment] for when and how. Servers
 * that cannot add songs (1.21.4) return [SculkFailure.UnsupportedCapability].
 */
@SculkExperimental
public fun BootstrapContext.registerJukeboxSong(key: Key, spec: JukeboxSongSpec): SculkResult<TypedKey<JukeboxSong>> {
    val adapter = RegistryContent.modern("JUKEBOX_SONG") ?: return RegistryContent.unsupported("Custom jukebox songs")
    return RegistryContent.register(this, RegistryKey.JUKEBOX_SONG, key) { typed -> adapter.jukeboxSong(this, typed, spec) }
}

/**
 * Registers [spec] as the instrument [key]; see [registerEnchantment] for when and how. Servers
 * that cannot add instruments (1.21.4), and servers before 26.3 have no durability damage; both
 * return [SculkFailure.UnsupportedCapability].
 */
@SculkExperimental
public fun BootstrapContext.registerInstrument(key: Key, spec: InstrumentSpec): SculkResult<TypedKey<MusicInstrument>> {
    val adapter = RegistryContent.modern("INSTRUMENT") ?: return RegistryContent.unsupported("Custom instruments")
    if (spec.durabilityDamage != null && !RegistryContent.instrumentDurability) {
        return SculkFailure.UnsupportedCapability("Instrument durability damage", "added in Paper 26.3", "Leave durabilityDamage null.")
    }
    return RegistryContent.register(this, RegistryKey.INSTRUMENT, key) { typed -> adapter.instrument(this, typed, spec) }
}

/**
 * Registers [spec] as the trim material [key]; see [registerEnchantment] for when and how. Servers
 * before 26.2 cannot add trim materials and return [SculkFailure.UnsupportedCapability].
 */
@SculkExperimental
public fun BootstrapContext.registerTrimMaterial(key: Key, spec: TrimMaterialSpec): SculkResult<TypedKey<TrimMaterial>> {
    val adapter = RegistryContent.modern("TRIM_MATERIAL") ?: return RegistryContent.unsupported("Custom trim materials")
    return RegistryContent.register(this, RegistryKey.TRIM_MATERIAL, key) { typed -> adapter.trimMaterial(this, typed, spec) }
}

/**
 * Registers [spec] as the trim pattern [key]; see [registerEnchantment] for when and how. Servers
 * before 26.2 cannot add trim patterns and return [SculkFailure.UnsupportedCapability].
 */
@SculkExperimental
public fun BootstrapContext.registerTrimPattern(key: Key, spec: TrimPatternSpec): SculkResult<TypedKey<TrimPattern>> {
    val adapter = RegistryContent.modern("TRIM_PATTERN") ?: return RegistryContent.unsupported("Custom trim patterns")
    return RegistryContent.register(this, RegistryKey.TRIM_PATTERN, key) { typed -> adapter.trimPattern(this, typed, spec) }
}

/** Registers [spec] as the banner pattern [key]; see [registerEnchantment] for when and how. */
@SculkExperimental
public fun BootstrapContext.registerBannerPattern(key: Key, spec: BannerPatternSpec): SculkResult<TypedKey<PatternType>> =
    RegistryContent.register(this, RegistryKey.BANNER_PATTERN, key) { typed ->
        RegistryAdapters.compose.compose<PatternType, BannerPatternRegistryEntry.Builder>(this, RegistryKey.BANNER_PATTERN) { registry, _ ->
            registry.register(typed) { builder -> builder.assetId(spec.assetId).translationKey(spec.translationKey) }
        }
    }

/** Registers [spec] as the painting variant [key]; see [registerEnchantment] for when and how. */
@SculkExperimental
public fun BootstrapContext.registerPaintingVariant(key: Key, spec: PaintingVariantSpec): SculkResult<TypedKey<Art>> =
    RegistryContent.register(this, RegistryKey.PAINTING_VARIANT, key) { typed ->
        RegistryAdapters.compose.compose<Art, PaintingVariantRegistryEntry.Builder>(this, RegistryKey.PAINTING_VARIANT) { registry, _ ->
            registry.register(typed) { builder ->
                builder.assetId(spec.assetId).width(spec.width).height(spec.height)
                spec.title?.let(builder::title)
                spec.author?.let(builder::author)
            }
        }
    }

/** The registries that are writable only on newer servers. */
@SculkInternal
public interface ContentAdapter {
    /** Adds [spec] as jukebox song [key] during bootstrap. */
    public fun jukeboxSong(context: BootstrapContext, key: TypedKey<JukeboxSong>, spec: JukeboxSongSpec)

    /** Adds [spec] as goat horn instrument [key] during bootstrap. */
    public fun instrument(context: BootstrapContext, key: TypedKey<MusicInstrument>, spec: InstrumentSpec)

    /** Adds [spec] as trim material [key] during bootstrap. */
    public fun trimMaterial(context: BootstrapContext, key: TypedKey<TrimMaterial>, spec: TrimMaterialSpec)

    /** Adds [spec] as trim pattern [key] during bootstrap. */
    public fun trimPattern(context: BootstrapContext, key: TypedKey<TrimPattern>, spec: TrimPatternSpec)

    /** Adds [spec] as mob variant [key] during bootstrap. */
    public fun mobVariant(context: BootstrapContext, key: Key, spec: MobVariantSpec)

    /** Whether this server can add [spec]'s sound variants: Paper 26.4 made them writable. */
    public fun hasSoundVariants(spec: MobSoundVariantSpec): Boolean

    /** [sets] are the spec's sounds in the order Paper's `SoundSet.of` takes them, adult first. */
    public fun mobSoundVariant(context: BootstrapContext, key: Key, spec: MobSoundVariantSpec, sets: List<List<Key>>)

    /** Adds world clock [key] during bootstrap. */
    public fun worldClock(context: BootstrapContext, key: Key)

    /** Adds [spec] as timeline [key] during bootstrap. */
    public fun timeline(context: BootstrapContext, key: Key, spec: TimelineSpec)
}

internal object RegistryContent {
    private const val MODERN_ADAPTER = "studio.sculk.registry.adapter.ModernContentAdapter"

    // Registry entry keys this plugin's bootstrap has claimed, as "registry entry"; a second claim is a programming error.
    private val claimed: MutableSet<String> = ConcurrentHashMap.newKeySet()

    // Each RegistryEvents field exists only on the servers whose registry accepts entries.
    private val writable: Set<String> by lazy { RegistryEvents::class.java.fields.mapTo(HashSet()) { it.name } }

    private val adapter: ContentAdapter by lazy {
        Class.forName(
            MODERN_ADAPTER,
            true,
            RegistryContent::class.java.classLoader,
        ).getDeclaredConstructor().newInstance() as ContentAdapter
    }

    val instrumentDurability: Boolean by lazy {
        runCatching {
            Class.forName("io.papermc.paper.registry.data.InstrumentRegistryEntry\$Builder").methods.any { it.name == "durabilityDamage" }
        }.getOrDefault(false)
    }

    /** The adapter, where the server's [field] of `RegistryEvents` says the registry accepts entries. */
    fun modern(field: String): ContentAdapter? = if (field in writable) adapter else null

    fun unsupported(capability: String): SculkFailure = SculkFailure.UnsupportedCapability(
        capability,
        "this server's registry does not accept new entries",
        "Check the server version against https://docs.sculk.studio/reference/compatibility/ and skip this content on older servers.",
    )

    fun <T : Keyed> register(
        context: BootstrapContext,
        registry: RegistryKey<T>,
        key: Key,
        add: (TypedKey<T>) -> Unit,
    ): SculkResult<TypedKey<T>> = claim(context, registry.key(), key) {
        TypedKey.create(registry, key).also(add)
    }

    /**
     * Claims [key] in the registry named [registry] and runs [add]: the checks every registration shares, for
     * registries whose `RegistryKey` the floor API lacks.
     */
    fun <R> claim(context: BootstrapContext, registry: Key, key: Key, add: () -> R): SculkResult<R> {
        if (key.namespace() == Key.MINECRAFT_NAMESPACE) {
            return SculkFailure.InvalidInput(
                "${registry.asString()} entry",
                "a key in the plugin's own namespace",
                key.asString(),
                hint = "Change vanilla entries with modifyEntries.",
            )
        }
        require(claimed.add("${registry.asString()} ${key.asString()}")) {
            "${key.asString()} is already registered in ${registry.asString()}"
        }
        val added = add()
        context.logger.debug("Registering {} in {}", key.asString(), registry.asString())
        return SculkResult.success(added)
    }

    fun <T : Keyed> keySet(registry: RegistryKey<T>, keys: EntryKeys, tags: ComposeTags): RegistryKeySet<T> = when (keys) {
        is EntryKeys.Tag -> try {
            tags.tag(TagKey.create(registry, keys.key))
        } catch (missing: IllegalStateException) {
            throw IllegalStateException(
                "the ${registry.key().asString()} tag #${keys.key.asString()} does not exist on this server",
                missing,
            )
        }

        is EntryKeys.Entries -> RegistrySet.keySet(registry, keys.keys.map { TypedKey.create(registry, it) })
    }
}
