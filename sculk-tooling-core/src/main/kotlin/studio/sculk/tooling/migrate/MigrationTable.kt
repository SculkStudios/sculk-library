package studio.sculk.tooling.migrate

import studio.sculk.annotation.SculkInternal

/** A 5.x artifact's 6 replacement; [note] is set when code using it needs a person as well. */
@SculkInternal
public data class ModuleMove(val to: String?, val note: String? = null)

/** A 5.x class's 6 name; [note] is set when its shape changed and call sites need a person. */
@SculkInternal
public data class TypeMove(val to: String, val note: String? = null)

/** A usage that no rewrite can fix safely, matched per line. */
@SculkInternal
public data class UsageNote(val pattern: Regex, val note: String)

/**
 * What Migrate knows about Sculk 5.2 and 6: artifact moves, class moves, classes that kept their name and
 * package, and usages that need a person. Every 6 name here was checked against the 6 sources; anything a
 * 5.x import names that is in none of these tables is reported, never guessed (MIGRATION_5_TO_6.md).
 */
@SculkInternal
public object MigrationTable {
    /** The JitPack group Sculk 5 was published under. */
    public const val GROUP_5: String = "com.github.SculkStudios.sculk-library"

    /** The group Sculk 6 is published under. */
    public const val GROUP_6: String = "studio.sculk"

    private const val GUIDE = "see MIGRATION_5_TO_6.md"

    /** 5.x artifact name to its 6 artifact; a null target means the artifact split and a person picks. */
    public val MODULES: Map<String, ModuleMove> = mapOf(
        "sculk-bom" to ModuleMove("sculk-bom"),
        "sculk-common" to
            ModuleMove("sculk-core", "scheduler, coroutine scope and tasks moved to sculk-coroutines; add it if you used them"),
        "sculk-platform" to ModuleMove("sculk-paper"),
        "sculk-text" to ModuleMove("sculk-text", "SculkMessages, SculkTheme and MinecraftFont were replaced; $GUIDE"),
        "sculk-config" to ModuleMove("sculk-config"),
        "sculk-series" to ModuleMove("sculk-registry", "string lookups became registry keys; $GUIDE"),
        "sculk-items" to ModuleMove("sculk-items", "ItemBuilder became the immutable ItemSpec; $GUIDE"),
        "sculk-integrations" to ModuleMove(
            null,
            "split per integration: sculk-permissions, sculk-luckperms, sculk-vault, sculk-placeholderapi, " +
                "sculk-miniplaceholders, sculk-nexo, sculk-oraxen, sculk-itemsadder",
        ),
        "sculk-commands" to ModuleMove("sculk-commands", "add sculk-commands-paper or sculk-commands-velocity for the platform"),
        "sculk-gui" to ModuleMove("sculk-inventory", "menus are state-driven and diff-rendered; rewrite them; $GUIDE"),
        "sculk-hud" to ModuleMove("sculk-presentation", "HUD surfaces are a render graph now; rewrite them; $GUIDE"),
        "sculk-visual" to ModuleMove("sculk-scenes", "particles and sounds moved to sculk-effects; holograms are scene nodes; $GUIDE"),
        "sculk-data" to ModuleMove("sculk-data", "drivers are separate artifacts: add sculk-data-sqlite, -mysql, -mariadb or -postgres"),
        "sculk-packets-api" to ModuleMove("sculk-packets-api"),
        "sculk-packets-packetevents" to ModuleMove("sculk-packets-packetevents"),
        "sculk-packets-protocollib" to ModuleMove("sculk-packets-protocollib"),
        "sculk-discord" to ModuleMove("sculk-discord"),
        "sculk-discord-jda" to ModuleMove("sculk-discord-jda"),
        "sculk-web" to ModuleMove("sculk-web"),
        "sculk-web-ktor" to ModuleMove("sculk-web-ktor"),
    )

    private val DISCORD_MOVED = listOf(
        "webhook" to listOf("AllowedMentions", "DiscordWebhook", "EmbedField", "EmbedFooter"),
        "message" to listOf(
            "Button", "ButtonStyle", "Container", "ContainerBuilder", "DiscordMessage", "EntityKind", "EntitySelect", "MediaGallery",
            "MediaItem", "MessageComponent", "RowBuilder", "Section", "SectionAccessory", "SectionBuilder", "SelectMenu", "SelectOption",
            "Thumbnail",
        ),
        "command" to listOf("CommandOption"),
        "interaction" to listOf("ComponentInteraction", "Interaction", "Modal", "OptionValue"),
    )

    /** 5.x class to its 6 class. */
    public val TYPES: Map<String, TypeMove> = buildMap {
        put(
            "studio.sculk.platform.SculkPlugin",
            TypeMove("studio.sculk.paper.SculkPaperPlugin", "override fun setup() becomes override suspend fun start(); $GUIDE"),
        )
        put("studio.sculk.platform.ServiceRegistry", TypeMove("studio.sculk.service.ServiceRegistry", "it is no longer a SculkHandle"))
        put(
            "studio.sculk.integrations.CustomItems",
            TypeMove("studio.sculk.item.CustomItems", "one per plugin from CustomItems(runtime), not an object; $GUIDE"),
        )
        put("studio.sculk.items.ItemSpec", TypeMove("studio.sculk.item.ItemSpec"))
        listOf("Billboard", "PacketDirection", "PacketPriority").forEach {
            put("studio.sculk.packets.$it", TypeMove("studio.sculk.packet.$it"))
        }
        DISCORD_MOVED.forEach { (sub, names) ->
            names.forEach { put("studio.sculk.discord.$sub.$it", TypeMove("studio.sculk.discord.$it")) }
        }
    }

    /** 5.x wildcard-imported package to its 6 package. */
    public val PACKAGES: Map<String, TypeMove> = buildMap {
        DISCORD_MOVED.forEach { (sub, _) ->
            put(
                "studio.sculk.discord.$sub",
                TypeMove(
                    "studio.sculk.discord",
                    if (sub ==
                        "message"
                    ) {
                        "Text and Row were renamed; $GUIDE"
                    } else {
                        null
                    },
                ),
            )
        }
        put("studio.sculk.packets", TypeMove("studio.sculk.packet", "backend types moved to studio.sculk.packet.spi; $GUIDE"))
        put("studio.sculk.items", TypeMove("studio.sculk.item", "ItemBuilder became ItemSpec; $GUIDE"))
    }

    /** Sculk 5 packages with no 6 package of that name: an import from one is 5.x API for certain. */
    public val REMOVED_PACKAGES: Set<String> = setOf(
        "studio.sculk.gui", "studio.sculk.hud", "studio.sculk.visual", "studio.sculk.platform", "studio.sculk.integrations",
        "studio.sculk.items", "studio.sculk.packets", "studio.sculk.packets.packetevents", "studio.sculk.packets.protocollib",
        "studio.sculk.series", "studio.sculk.series.registry", "studio.sculk.scheduler", "studio.sculk.coroutine", "studio.sculk.io",
        "studio.sculk.discord.message", "studio.sculk.discord.webhook", "studio.sculk.discord.command", "studio.sculk.discord.interaction",
    )

    /** Usages that compile against 5.x and need a person under 6. */
    public val USAGES: List<UsageNote> = listOf(
        UsageNote(
            Regex("""SculkResult\s*\.\s*(failure|Failure)\s*\("""),
            "SculkResult.Failure is a sealed hierarchy of SculkFailure types in 6; pick one",
        ),
        UsageNote(
            Regex("""\bSculkScheduler\b|\brunSync\s*\(|\brunAsync\s*\("""),
            "the scheduler became execution contexts: withEntity, withRegion, withGlobal, withAsync",
        ),
        UsageNote(
            Regex("""\blaunchMain\s*\(|\blaunchAsync\s*\("""),
            "use sculk.scope.launch(sculk.dispatchers.global) or .async; the default is no longer async",
        ),
        UsageNote(Regex("""^\s*\+\s*[A-Za-z_][\w.]*\s*$"""), "unaryPlus registration is gone; use commands { register(spec) } in start()"),
        UsageNote(Regex("""(^|[^\w.])keep\s*\("""), "keep(handle) is gone; resources are scoped, or scope.own(handle)"),
        UsageNote(Regex("""\bsculk\.events\.listen\b"""), "use events.listen<T> { } (immediate) or events.observe<T> { } (suspending)"),
        UsageNote(Regex("""\bLegacyCodes\b"""), "legacy colour codes are not part of the 6 API"),
        UsageNote(Regex("""\bItemBuilder\b|\bSkullItemBuilder\b"""), "ItemBuilder became the immutable ItemSpec"),
        UsageNote(
            Regex("""\bSculkMessages\b|\bSculkTheme\b|\bMinecraftFont\b"""),
            "text rendering moved to sculk-text's Text and GlyphWidths; $GUIDE",
        ),
    )

    /** The JitPack repository, which only Sculk 5 needed. */
    public val JITPACK: UsageNote =
        UsageNote(Regex("""jitpack\.io"""), "Sculk 6 is on Maven Central; drop JitPack unless something else needs it")
}
