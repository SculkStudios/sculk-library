package studio.sculk.itest.registry

import org.bukkit.World
import studio.sculk.world.ClockKey
import studio.sculk.world.TimelineKey
import studio.sculk.world.WorldTime
import studio.sculk.registry.TimeMarker
import studio.sculk.registry.TimelineSpec
import studio.sculk.registry.registerTimeline
import studio.sculk.registry.registerWorldClock
import io.papermc.paper.plugin.bootstrap.BootstrapContext
import io.papermc.paper.plugin.bootstrap.PluginBootstrap
import io.papermc.paper.registry.RegistryKey
import io.papermc.paper.registry.TypedKey
import io.papermc.paper.registry.data.EnchantmentRegistryEntry
import io.papermc.paper.registry.event.RegistryEvents
import io.papermc.paper.registry.keys.EnchantmentKeys
import io.papermc.paper.registry.set.RegistrySet
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TranslatableComponent
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Chest
import org.bukkit.block.Jukebox
import org.bukkit.damage.DamageSource
import org.bukkit.enchantments.Enchantment
import org.bukkit.entity.Cat
import org.bukkit.entity.Cow
import org.bukkit.entity.Player
import org.bukkit.entity.Wolf
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.inventory.EquipmentSlotGroup
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.ArmorMeta
import org.bukkit.inventory.meta.MusicInstrumentMeta
import org.bukkit.inventory.meta.trim.ArmorTrim
import org.bukkit.loot.LootTables
import org.bukkit.loot.Lootable
import org.bukkit.plugin.java.JavaPlugin
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.advancement.AdvancementSpec
import studio.sculk.advancement.Advancements
import studio.sculk.advancement.registerAdvancements
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrNull
import studio.sculk.getOrThrow
import studio.sculk.item.item
import studio.sculk.itest.bot.BotDriver
import studio.sculk.itest.bot.BotEvent
import studio.sculk.itest.bot.slots
import studio.sculk.itest.harness.Scenarios
import studio.sculk.itest.harness.awaitValue
import studio.sculk.loot.LootEntry
import studio.sculk.loot.LootRule
import studio.sculk.loot.Loot
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.Sculk
import studio.sculk.entity.setSoundVariant
import studio.sculk.entity.setVariant
import studio.sculk.entity.soundVariant
import studio.sculk.registry.BannerPatternSpec
import studio.sculk.registry.CatVariantSpec
import studio.sculk.registry.CowSoundVariantSpec
import studio.sculk.registry.DamageTypeSpec
import studio.sculk.registry.EnchantmentSpec
import studio.sculk.registry.EntryKeys
import studio.sculk.registry.InstrumentSpec
import studio.sculk.registry.JukeboxSongSpec
import studio.sculk.registry.PaintingVariantSpec
import studio.sculk.registry.RegistryEntrySet
import studio.sculk.registry.Registries
import studio.sculk.registry.SoundEventRef
import studio.sculk.registry.TrimMaterialSpec
import studio.sculk.registry.TrimPatternSpec
import studio.sculk.registry.UnknownEntry
import studio.sculk.registry.WolfSoundVariantSpec
import studio.sculk.registry.WolfSounds
import studio.sculk.registry.composeRegistry
import studio.sculk.registry.discoverDatapack
import studio.sculk.registry.modifyEntries
import studio.sculk.registry.registerBannerPattern
import studio.sculk.registry.registerDamageType
import studio.sculk.registry.registerEnchantment
import studio.sculk.registry.registerInstrument
import studio.sculk.registry.registerMobSoundVariant
import studio.sculk.registry.registerMobVariant
import studio.sculk.registry.registerJukeboxSong
import studio.sculk.registry.registerPaintingVariant
import studio.sculk.registry.registerTags
import studio.sculk.registry.registerTrimMaterial
import studio.sculk.registry.registerTrimPattern
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal val ECHO: Key = Key.key("sculk-itest:echo")
internal val LIFESTEAL: Key = Key.key("sculk-itest:lifesteal")
internal val BLEED: Key = Key.key("sculk-itest:bleed")
internal val THEME: Key = Key.key("sculk-itest:theme")
internal val HORN: Key = Key.key("sculk-itest:horn")
internal val TRIM: Key = Key.key("sculk-itest:sculk")
internal val ROOT: Key = Key.key("sculk-itest:root")
internal val CUSTOM_TAG: Key = Key.key("sculk-itest:custom")
internal val VARIANT: Key = Key.key("sculk-itest:sculk")

internal val SEASON: Key = Key.key("sculk-itest:season")

/** What each typed registration returned at bootstrap; the bootstrap and the plugin share a class loader. */
internal val BOOTSTRAPPED: MutableMap<String, SculkResult<*>> = ConcurrentHashMap()

/** Adds registry content, tags and advancements, raises Sharpness's maximum level and ships a datapack, all at bootstrap. */
@OptIn(SculkExperimental::class)
class RegistryCheckBootstrap : PluginBootstrap {
    override fun bootstrap(context: BootstrapContext) {
        context.composeRegistry<Enchantment, EnchantmentRegistryEntry.Builder>(RegistryKey.ENCHANTMENT) { registry ->
            registry.register(TypedKey.create(RegistryKey.ENCHANTMENT, ECHO)) { builder ->
                builder.description(Component.text("Echo"))
                    .supportedItems(RegistrySet.keySet(RegistryKey.ITEM, TypedKey.create(RegistryKey.ITEM, Key.key("minecraft:diamond_sword"))))
                    .anvilCost(1)
                    .maxLevel(3)
                    .weight(10)
                    .minimumCost(EnchantmentRegistryEntry.EnchantmentCost.of(1, 1))
                    .maximumCost(EnchantmentRegistryEntry.EnchantmentCost.of(3, 1))
                    .activeSlots(EquipmentSlotGroup.MAINHAND)
            }
        }
        context.modifyEntries<Enchantment, EnchantmentRegistryEntry.Builder>(RegistryKey.ENCHANTMENT, listOf(EnchantmentKeys.SHARPNESS)) { _, builder ->
            builder.maxLevel(10)
        }
        context.discoverDatapack(javaClass.classLoader, "sculk-pack", "sculk-itest")

        fun text(value: String): Component = Component.text(value)
        BOOTSTRAPPED["enchantment"] = context.registerEnchantment(
            LIFESTEAL,
            EnchantmentSpec(
                text("Lifesteal"),
                EntryKeys.tag(Key.key("minecraft:swords")),
                setOf(EquipmentSlotGroup.MAINHAND),
                maxLevel = 3,
                exclusiveWith = EntryKeys.of(Key.key("minecraft:sharpness")),
            ),
        )
        BOOTSTRAPPED["vanilla-namespace"] = context.registerDamageType(Key.key("minecraft:bleed"), DamageTypeSpec("bleed"))
        BOOTSTRAPPED["damage-type"] = context.registerDamageType(BLEED, DamageTypeSpec("sculk_itest.bleed"))
        val cat = SoundEventRef.registered(Key.key("minecraft:music_disc.cat"))
        BOOTSTRAPPED["jukebox-song"] = context.registerJukeboxSong(THEME, JukeboxSongSpec(cat, text("Sculk Theme"), lengthSeconds = 30f, comparatorOutput = 7))
        val horn = SoundEventRef.registered(Key.key("minecraft:item.goat_horn.sound.0"))
        BOOTSTRAPPED["instrument"] = context.registerInstrument(HORN, InstrumentSpec(horn, text("Sculk Horn"), durationSeconds = 3f, range = 64f))
        BOOTSTRAPPED["trim-material"] = context.registerTrimMaterial(TRIM, TrimMaterialSpec(Key.key("sculk-itest:sculk"), text("Sculk")))
        BOOTSTRAPPED["trim-pattern"] = context.registerTrimPattern(TRIM, TrimPatternSpec(Key.key("sculk-itest:sculk"), text("Sculk")))
        BOOTSTRAPPED["banner-pattern"] = context.registerBannerPattern(TRIM, BannerPatternSpec(Key.key("sculk-itest:sculk"), "sculk_itest.sculk"))
        BOOTSTRAPPED["painting"] = context.registerPaintingVariant(TRIM, PaintingVariantSpec(Key.key("sculk-itest:sculk"), 2, 1))
        BOOTSTRAPPED["cat-variant"] = context.registerMobVariant(VARIANT, CatVariantSpec(Key.key("sculk-itest:entity/cat/sculk")))
        val bell = Key.key("minecraft:block.note_block.bell")
        val wolf = WolfSounds(bell, bell, bell, bell, bell, bell, bell)
        BOOTSTRAPPED["wolf-sound-variant"] = context.registerMobSoundVariant(VARIANT, WolfSoundVariantSpec(wolf))
        BOOTSTRAPPED["cow-sound-variant"] = context.registerMobSoundVariant(VARIANT, CowSoundVariantSpec(bell, bell, bell, bell))
        BOOTSTRAPPED["world-clock"] = context.registerWorldClock(SEASON)
        BOOTSTRAPPED["timeline"] = context.registerTimeline(
            SEASON,
            TimelineSpec(SEASON, periodTicks = 96_000, markers = mapOf(Key.key("sculk-itest:harvest") to TimeMarker(72_000))),
        )
        BOOTSTRAPPED["enchantment-tags"] = context.registerTags(RegistryKey.ENCHANTMENT) {
            add(CUSTOM_TAG, LIFESTEAL)
            add(Key.key("minecraft:in_enchanting_table"), LIFESTEAL)
        }
        BOOTSTRAPPED["item-tags"] = context.registerTags(RegistryKey.ITEM) {
            add(Key.key("sculk-itest:blades"), Key.key("minecraft:diamond_sword"))
            include(Key.key("sculk-itest:blades"), Key.key("minecraft:swords"))
        }
        BOOTSTRAPPED["advancements"] = context.registerAdvancements(
            listOf(AdvancementSpec(ROOT, text("Sculk Root"), text("Proved by the registry suite"), item(Material.SCULK), background = Key.key("minecraft:gui/advancements/backgrounds/stone"))),
        )
    }
}

/** Checks the bootstrap changes once the server runs, partly through a real client, writes `results.properties` and stops the server. */
@OptIn(SculkExperimental::class)
class RegistryCheckPlugin :
    JavaPlugin(),
    Listener {
    private val results = Scenarios()
    private val joined = CompletableFuture<Player>()
    private val death = CompletableFuture<Component?>()

    private lateinit var sculk: PaperRuntime

    override fun onEnable() {
        sculk = Sculk.attach(this)
        server.pluginManager.registerEvents(this, this)
        server.globalRegionScheduler.run(this) {
            check()
            thread(name = "registry-check") { withClient() }
        }
    }

    override fun onDisable() {
        sculk.close()
    }

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        joined.complete(event.player)
    }

    @EventHandler
    fun onDeath(event: PlayerDeathEvent) {
        death.complete(event.deathMessage())
    }

    private fun check() {
        results.verdict("composed-enchantment") {
            val echo = Registries.get(RegistryKey.ENCHANTMENT, ECHO).getOrNull()
            (echo?.maxLevel == 3) to "echo $echo, max level ${echo?.maxLevel}"
        }
        results.verdict("modified-entry") {
            val sharpness = Registries.get(RegistryKey.ENCHANTMENT, Key.key("minecraft:sharpness")).getOrThrow()
            (sharpness.maxLevel == 10) to "sharpness max level ${sharpness.maxLevel}"
        }
        results.verdict("datapack-tag") {
            val tagged = Registries.tag(RegistryKey.BLOCK, Key.key("sculk-itest:tested")).getOrNull()?.map { it.key().asString() }?.toSet()
            (tagged == setOf("minecraft:stone", "minecraft:granite")) to "tag holds $tagged"
        }
        results.verdict("missing-entries-are-reported") {
            val entry = Registries.get(RegistryKey.ENCHANTMENT, Key.key("sculk-itest:nope"))
            val tag = Registries.tag(RegistryKey.BLOCK, Key.key("sculk-itest:nope"))
            val hinted = (entry as? SculkFailure)?.hint?.contains("PluginBootstrap") == true
            (entry is SculkFailure && tag is SculkFailure && hinted) to "entry $entry, tag $tag"
        }
        results.verdict("renamed-keys-resolve-on-every-version") {
            // chain became iron_chain inside the supported range; either name finds the item on every server.
            val old = Registries.get(RegistryKey.ITEM, Key.key("minecraft:chain")).getOrNull()?.key()?.asString()
            val new = Registries.get(RegistryKey.ITEM, Key.key("minecraft:iron_chain")).getOrNull()?.key()?.asString()
            val potion = Registries.get(RegistryKey.ENTITY_TYPE, Key.key("minecraft:potion"))
            val modern = Registries.get(RegistryKey.ENTITY_TYPE, Key.key("minecraft:splash_potion")).getOrNull()?.key()?.value() == "splash_potion"
            val split = if (modern) potion is SculkFailure.InvalidInput && potion.hint?.contains("split") == true else potion.getOrNull() != null
            (old != null && old == new && split) to "chain finds $old, iron_chain finds $new, potion gives $potion"
        }
        results.verdict("names-parse-leniently") {
            val parsed = listOf(
                Registries.parse(RegistryKey.ITEM, "DIAMOND_SWORD"),
                Registries.parse(RegistryKey.ITEM, "Diamond Sword"),
                Registries.parse(RegistryKey.MOB_EFFECT, "INCREASE_DAMAGE"),
                Registries.parse(RegistryKey.ATTRIBUTE, "GENERIC_MAX_HEALTH"),
                Registries.parse(RegistryKey.PARTICLE_TYPE, "REDSTONE"),
                Registries.parse(RegistryKey.SOUND_EVENT, "ENTITY_EXPERIENCE_ORB_PICKUP"),
                Registries.parse(RegistryKey.ENCHANTMENT, "DAMAGE_ALL"),
            ).map { it.getOrNull()?.key()?.asString() }
            val expected = listOf(
                "minecraft:diamond_sword", "minecraft:diamond_sword", "minecraft:strength", "minecraft:max_health",
                "minecraft:dust", "minecraft:entity.experience_orb.pickup", "minecraft:sharpness",
            )
            val typo = Registries.parse(RegistryKey.ENCHANTMENT, "sharpnes") as? UnknownEntry
            val completions = Registries.suggest(RegistryKey.ITEM, "diamond_s").map { it.asString() }
            val ok = parsed == expected && typo?.suggestions?.firstOrNull()?.value() == "sharpness" && "minecraft:diamond_sword" in completions
            ok to "parsed $parsed, typo ${typo?.describe()}, completions $completions"
        }
        results.verdict("every-legacy-name-resolves") {
            // Each generated line resolves on this server, or names an entry Minecraft removed since.
            val registries = mapOf(
                "banner_pattern" to RegistryKey.BANNER_PATTERN, "enchantment" to RegistryKey.ENCHANTMENT,
                "worldgen/biome" to RegistryKey.BIOME, "entity_type" to RegistryKey.ENTITY_TYPE, "mob_effect" to RegistryKey.MOB_EFFECT,
                "potion" to RegistryKey.POTION, "instrument" to RegistryKey.INSTRUMENT, "particle_type" to RegistryKey.PARTICLE_TYPE,
                "attribute" to RegistryKey.ATTRIBUTE, "map_decoration_type" to RegistryKey.MAP_DECORATION_TYPE,
                "sound_event" to RegistryKey.SOUND_EVENT, "item" to RegistryKey.ITEM, "block" to RegistryKey.BLOCK,
            )
            val text = checkNotNull(Registries::class.java.getResourceAsStream("legacy-names.txt")).bufferedReader().use { it.readText() }
            val lines = text.lines().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }
            val failed = lines.filter { line ->
                val parts = line.split(' ')
                val registry = registries[parts[0]] ?: return@filter true
                when (val result = Registries.parse(registry, parts[1])) {
                    is SculkResult.Success -> false
                    // Removed entries, and split ones whose hint names the part Bukkit chose, are explained rather than resolved.
                    is UnknownEntry ->
                        result.reason?.contains("removed") != true && result.suggestions.none { it.value() == parts[3].substringAfter(':') }
                    else -> true
                }
            }
            (lines.isNotEmpty() && failed.isEmpty()) to "${lines.size} legacy names, unresolved: $failed"
        }
        results.verdict("entry-set") {
            val set = RegistryEntrySet.parse(RegistryKey.BLOCK, listOf("#sculk-itest:tested", "minecraft:dirt", "!minecraft:granite")).getOrThrow()
            val resolved = set.resolve().getOrThrow().map { it.key().asString() }.toSet()
            val typo = RegistryEntrySet.parse(RegistryKey.BLOCK, listOf("minecraft:stoen")).getOrThrow().resolve()
            (resolved == setOf("minecraft:stone", "minecraft:dirt") && typo is SculkFailure) to "resolved $resolved, typo $typo"
        }
        results.verdict("blocks-resolve-to-materials") {
            val stone = Registries.get(RegistryKey.BLOCK, Key.key("minecraft:stone")).getOrNull()
            (stone != null && Material.STONE.isBlock) to "stone block type $stone"
        }
        results.verdict("a-custom-enchantment-is-applied-and-read-back") {
            val lifesteal = Registries.get(RegistryKey.ENCHANTMENT, LIFESTEAL).getOrThrow()
            val sharpness = Registries.get(RegistryKey.ENCHANTMENT, Key.key("minecraft:sharpness")).getOrThrow()
            val sword = ItemStack.of(Material.DIAMOND_SWORD).apply { addEnchantment(lifesteal, 2) }
            val level = sword.getEnchantmentLevel(lifesteal)
            val fits = lifesteal.canEnchantItem(ItemStack.of(Material.IRON_SWORD)) && !lifesteal.canEnchantItem(ItemStack.of(Material.STICK))
            (BOOTSTRAPPED["enchantment"] is SculkResult.Success<*> && level == 2 && fits && lifesteal.conflictsWith(sharpness)) to
                "bootstrap ${BOOTSTRAPPED["enchantment"]}, level $level, fits swords only $fits, conflicts ${lifesteal.conflictsWith(sharpness)}"
        }
        results.verdict("vanilla-namespaces-are-refused") {
            (BOOTSTRAPPED["vanilla-namespace"] is SculkFailure.InvalidInput) to "${BOOTSTRAPPED["vanilla-namespace"]}"
        }
        results.verdict("tags-hold-custom-entries") {
            val custom = Registries.isTagged(RegistryKey.ENCHANTMENT, CUSTOM_TAG, LIFESTEAL).getOrNull()
            val table = Registries.isTagged(RegistryKey.ENCHANTMENT, Key.key("minecraft:in_enchanting_table"), LIFESTEAL).getOrNull()
            val blades = Registries.tag(RegistryKey.ITEM, Key.key("sculk-itest:blades")).getOrNull()?.map { it.key().value() }?.toSet().orEmpty()
            val ok = custom == true && table == true && "diamond_sword" in blades && "iron_sword" in blades
            ok to "custom $custom, enchanting table $table, blades $blades, bootstrap ${BOOTSTRAPPED["enchantment-tags"]} ${BOOTSTRAPPED["item-tags"]}"
        }
        results.verdict("banner-patterns-and-paintings-register") {
            val banner = Registries.get(RegistryKey.BANNER_PATTERN, TRIM).getOrNull()
            val painting = Registries.get(RegistryKey.PAINTING_VARIANT, TRIM).getOrNull()
            (banner != null && painting?.blockWidth == 2) to "banner $banner, painting $painting"
        }
        results.verdict("an-instrument-is-on-a-horn-or-unsupported") {
            when (val registered = BOOTSTRAPPED["instrument"]) {
                is SculkFailure.UnsupportedCapability -> true to "unsupported"
                is SculkResult.Success<*> -> {
                    val instrument = Registries.get(RegistryKey.INSTRUMENT, HORN).getOrThrow()
                    val horn = ItemStack.of(Material.GOAT_HORN)
                    horn.editMeta(MusicInstrumentMeta::class.java) { it.instrument = instrument }
                    val read = (horn.itemMeta as MusicInstrumentMeta).instrument
                    (read == instrument) to "horn plays $read"
                }
                else -> false to "$registered"
            }
        }
        results.verdict("a-trim-is-applied-or-unsupported") {
            val material = BOOTSTRAPPED["trim-material"]
            val pattern = BOOTSTRAPPED["trim-pattern"]
            if (material is SculkFailure.UnsupportedCapability && pattern is SculkFailure.UnsupportedCapability) {
                true to "unsupported"
            } else {
                val trim = ArmorTrim(
                    Registries.get(RegistryKey.TRIM_MATERIAL, TRIM).getOrThrow(),
                    Registries.get(RegistryKey.TRIM_PATTERN, TRIM).getOrThrow(),
                )
                val armour = ItemStack.of(Material.IRON_CHESTPLATE)
                armour.editMeta(ArmorMeta::class.java) { it.trim = trim }
                val read = (armour.itemMeta as ArmorMeta).trim
                (read == trim) to "trim $read"
            }
        }
    }

    private fun withClient() {
        try {
            BotDriver("SculkBot", server.port).use { bot ->
                bot.await("JOINED", 60)
                joined.get(30, TimeUnit.SECONDS)
                val player = settled("SculkBot")
                val home = onPlayer(player) { player.location.clone() }
                jukebox(home.clone().add(3.0, 0.0, 0.0))
                variants(home.clone().add(-3.0, 0.0, 0.0))
                clocks(home.world)
                loot(bot, player, home.clone().add(0.0, 0.0, 3.0))
                advancement(bot, player)
                damage(bot, player)
            }
        } catch (failure: Throwable) {
            results.putIfAbsent("loot-is-injected-once-into-a-generated-chest", "FAIL: ${failure::class.simpleName}: ${failure.message}")
        }
        dataFolder.mkdirs()
        results.write(File(dataFolder, "results.properties"))
        server.globalRegionScheduler.run(this) { server.shutdown() }
    }

    private fun jukebox(at: Location) = results.verdict("a-jukebox-plays-a-custom-song-or-unsupported") {
        when (val registered = BOOTSTRAPPED["jukebox-song"]) {
            is SculkFailure.UnsupportedCapability -> true to "unsupported"
            is SculkResult.Success<*> -> onRegion(at) {
                val song = Registries.get(RegistryKey.JUKEBOX_SONG, THEME).getOrThrow()
                val disc = ItemStack.of(Material.MUSIC_DISC_CAT)
                disc.editMeta { meta -> meta.setJukeboxPlayable(meta.jukeboxPlayable.also { it.setSong(song) }) }
                at.block.type = Material.JUKEBOX
                val placed = at.block.state as Jukebox
                placed.setRecord(disc)
                placed.update()
                val state = at.block.state as Jukebox
                val started = state.isPlaying || state.startPlaying()
                val playing = (at.block.state as Jukebox).let { it.isPlaying && it.record.itemMeta.jukeboxPlayable.songKey.asString() == THEME.asString() }
                (started && playing) to "started $started, playing $playing, song ${state.record.itemMeta.jukeboxPlayable.songKey}"
            }
            else -> false to "$registered"
        }
    }

    private fun variants(at: Location) {
        results.verdict("a-custom-mob-variant-is-worn-or-unsupported") {
            when (val registered = BOOTSTRAPPED["cat-variant"]) {
                // Variant registries accept entries from 1.21.11; the floor is the only anchor without them.
                is SculkFailure.UnsupportedCapability -> (server.minecraftVersion == "1.21.4") to "unsupported on ${server.minecraftVersion}"
                is SculkResult.Success<*> -> onRegion(at) {
                    val cat = at.world.spawn(at, Cat::class.java)
                    val set = cat.setVariant(VARIANT)
                    val worn = cat.catType.key().asString()
                    cat.remove()
                    (set is SculkResult.Success<*> && worn == VARIANT.asString()) to "set $set, wearing $worn"
                }
                else -> false to "$registered"
            }
        }
        results.verdict("custom-sound-variants-are-used-or-unsupported") {
            // Paper 26.4 made sound variants writable, reached only through the compose event by registry key.
            val writable = RegistryEvents::class.java.methods.any { it.name == "compose" && it.parameterCount == 1 }
            val wolf = BOOTSTRAPPED["wolf-sound-variant"]
            val cow = BOOTSTRAPPED["cow-sound-variant"]
            if (!writable) {
                (wolf is SculkFailure.UnsupportedCapability && cow is SculkFailure.UnsupportedCapability) to "unsupported: wolf $wolf, cow $cow"
            } else {
                onRegion(at) {
                    val wolfEntity = at.world.spawn(at, Wolf::class.java)
                    val cowEntity = at.world.spawn(at, Cow::class.java)
                    val set = listOf(wolfEntity.setSoundVariant(VARIANT), cowEntity.setSoundVariant(VARIANT))
                    val heard = listOf(wolfEntity.soundVariant(), cowEntity.soundVariant())
                    wolfEntity.remove()
                    cowEntity.remove()
                    (set.all { it is SculkResult.Success<*> } && heard.all { it == VARIANT }) to "set $set, sound variants $heard"
                }
            }
        }
    }

    private fun clocks(world: World) = results.verdict("a-custom-clock-and-timeline-run-or-unsupported") {
        val clock = BOOTSTRAPPED["world-clock"]
        val timeline = BOOTSTRAPPED["timeline"]
        // Folia 26.3 forked Paper before clocks: the API decides, not the version.
        if (!WorldTime.isAvailable) {
            return@verdict (clock is SculkFailure.UnsupportedCapability && timeline is SculkFailure.UnsupportedCapability) to
                "unsupported: clock $clock, timeline $timeline"
        }
        val registered = WorldTime.timeline(TimelineKey(SEASON)).getOrThrow()
        val state = WorldTime.clock(world, ClockKey(SEASON)).getOrThrow()
        val listed = ClockKey(SEASON) in WorldTime.clocks().getOrThrow()
        val ok = listed && registered.clock == ClockKey(SEASON) && registered.periodTicks == 96_000 && !state.paused && state.rate == 1f
        ok to "listed $listed, timeline $registered, state $state"
    }

    private fun loot(bot: BotDriver, player: Player, at: Location) = results.verdict("loot-is-injected-once-into-a-generated-chest") {
        val scope = ResourceScope.root("loot-check")
        val gem = item(Material.EMERALD) { name = "Sculk Gem" }
        Loot(sculk).register(LootRule(setOf(LootTables.SIMPLE_DUNGEON.key), listOf(LootEntry(gem))), scope)
        onRegion(at) {
            at.block.type = Material.CHEST
            val chest = at.block.state as Chest
            (chest as Lootable).setLootTable(LootTables.SIMPLE_DUNGEON.lootTable)
            chest.update()
        }
        val counts = (1..2).map {
            bot.skipPending()
            onPlayer(player) { player.openInventory((at.block.state as Chest).inventory) }
            val content = bot.await("CONTENT", 30)
            onPlayer(player) { player.closeInventory() }
            bot.await("CLOSED", 30)
            content.slots().filterKeys { it < 27 }.values.count { it == "Sculk Gem" }
        }
        scope.close()
        (counts == listOf(1, 1)) to "gems in each opening $counts"
    }

    private fun advancement(bot: BotDriver, player: Player) {
        val advancements = Advancements(sculk)
        val root = ROOT.asString()
        results.verdict("an-advancement-is-granted-and-seen-by-the-client") {
            val granted = onPlayer(player) { advancements.grant(player.uniqueId, ROOT).getOrThrow() }
            // The plain serializer flattens the translatable announcement to its key.
            val done = eventually(bot, "ADVANCEMENTPROGRESS") { it.fields[0] == root && it.fields[1] == "1/1" }
            val announced = eventually(bot, "CHAT") { it.fields[0].contains("chat.type.advancement.task") }
            val sent = bot.count("ADVANCEMENT") { it.fields[0] == root && it.fields.getOrNull(2) == "Sculk Root" } > 0
            (granted && done && announced && sent && BOOTSTRAPPED["advancements"] is SculkResult.Success<*>) to
                "granted $granted, client done $done, announced $announced, sent $sent, ${advancementEvents(bot)}"
        }
        results.verdict("a-revoked-advancement-leaves-nothing-behind") {
            val revoked = onPlayer(player) { advancements.revoke(player.uniqueId, ROOT).getOrThrow() }
            // A root nobody has done is invisible, so the client loses it rather than seeing 0/1.
            val undone = eventually(bot, "ADVANCEMENTGONE") { it.fields[0] == root }
            val done = onPlayer(player) { advancements.isDone(player.uniqueId, ROOT).getOrThrow() }
            val again = onPlayer(player) { advancements.revoke(player.uniqueId, ROOT).getOrThrow() }
            val unknown = onPlayer(player) { advancements.grant(player.uniqueId, Key.key("sculk-itest:nope")) }
            (revoked && undone && !done && !again && unknown is SculkFailure.InvalidInput) to
                "revoked $revoked, client undone $undone, done $done, again $again, unknown $unknown, ${advancementEvents(bot)}"
        }
    }

    /** Whether more than [after] events of [kind] matching [matches] arrive within 30 seconds, counting ones already received. */
    private fun eventually(bot: BotDriver, kind: String, after: Int = 0, matches: (BotEvent) -> Boolean): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (System.nanoTime() < deadline) {
            if (bot.count(kind, matches) > after) return true
            bot.sees(kind, 500, matches)
        }
        return bot.count(kind, matches) > after
    }

    private fun advancementEvents(bot: BotDriver): String {
        val shown = mutableListOf<String>()
        listOf("ADVANCEMENT", "ADVANCEMENTPROGRESS", "ADVANCEMENTGONE").forEach { kind ->
            bot.count(kind) { if (it.fields[0].startsWith("sculk-itest:")) shown += it.toString(); false }
        }
        return shown.takeLast(6).toString()
    }

    private fun damage(bot: BotDriver, player: Player) = results.verdict("a-custom-damage-type-kills-with-its-death-message") {
        val bleed = Registries.get(RegistryKey.DAMAGE_TYPE, BLEED).getOrThrow()
        bot.skipPending()
        onPlayer(player) {
            player.isInvulnerable = false
            player.damage(1000.0, DamageSource.builder(bleed).build())
        }
        val message = death.get(30, TimeUnit.SECONDS) as? TranslatableComponent
        val seen = bot.await("CHAT", 30) { it.fields[0].contains("sculk_itest.bleed") }
        (message?.key() == "death.attack.sculk_itest.bleed") to "server ${message?.key()}, client $seen"
    }

    /** The player [name] once their entity accepts tasks, made invulnerable so the superflat cannot kill it mid-test. */
    private fun settled(name: String): Player = checkNotNull(
        awaitValue(60.seconds, 250.milliseconds) {
            server.getPlayerExact(name)?.takeIf { player -> runCatching { onPlayer(player) { player.isInvulnerable = true } }.isSuccess }
        },
    ) { "$name never settled in the world" }

    private fun <T> onPlayer(player: Player, action: () -> T): T {
        val result = CompletableFuture<T>()
        // An exception must reach the check; left in the scheduler it would only show as a timeout.
        val scheduled = player.scheduler.run(this, { runCatching(action).fold(result::complete, result::completeExceptionally) }, {
            result.completeExceptionally(IllegalStateException("${player.name} was removed before the task ran"))
        })
        if (scheduled == null) error("${player.name} is not in the world")
        return result.get(10, TimeUnit.SECONDS)
    }

    private fun <T> onRegion(location: Location, action: () -> T): T {
        val result = CompletableFuture<T>()
        server.regionScheduler.run(this, location) { runCatching(action).fold(result::complete, result::completeExceptionally) }
        return result.get(10, TimeUnit.SECONDS)
    }
}
