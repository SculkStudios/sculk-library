# Migrating from Sculk 5 to Sculk 6

Sculk 6 is a rewrite. There is no compatibility facade (ADR-0017). This guide maps every public
5.2.0 symbol to its 6 replacement and records behaviour that changed on purpose. The `sculkMigrate`
Gradle task does the mechanical part and lists the rest (see [Migrate](#migrate)).

Every public class and top-level function of the 5.x modules has a row below, checked against the 5.x ABI
dumps and the 6.0 ones; a symbol 6 does not keep says what to use instead. Members are grouped where they
moved together. The 5.2.0 surface is inventoried in `docs/research/a-sculk5-audit.md` §2.

## Modules

| Sculk 5 | Sculk 6 | Notes |
| --- | --- | --- |
| `sculk-common` | `sculk-core`, `sculk-coroutines` | Result, handles, version, tasks and clocks move to core; scheduler and coroutine scope are replaced by execution contexts and dispatchers. |
| `sculk-platform` | `sculk-paper` (+ `sculk-canvas`) | `SculkPlugin` becomes `SculkPaperPlugin`; `Sculk.attach(plugin)` is the primary entry point. |
| `sculk-text` | `sculk-text`, `sculk-placeholders` | Placeholders become a reactive, typed layer. |
| `sculk-config` | `sculk-config` | Same philosophy; comments and unknown keys survive a save, versioned migrations keep a backup, reload is transactional, and `${NAME}` environment placeholders resolve (ADR-0021). |
| `sculk-series` | `sculk-registry` | Registry keys, tags and sets replace string lookups; aliases only where upstream renamed. |
| `sculk-items` | `sculk-items` | `ItemBuilder` becomes an immutable `ItemSpec`; typed PDC absorbed here. |
| `sculk-integrations` | `sculk-permissions`, `sculk-luckperms`, `sculk-vault`, `sculk-placeholderapi`, `sculk-miniplaceholders`, `sculk-nexo`, `sculk-oraxen`, `sculk-itemsadder` | One artifact per integration; typed, cached adapters. |
| `sculk-commands` | `sculk-commands`, `sculk-commands-paper`, `sculk-commands-velocity` | Same `CommandSpec` idea; the neutral module has no Brigadier dependency, and each platform module compiles specs through that platform's own Brigadier API with native argument types (ADR-0022). The KSP annotation frontend is planned after 6.0. |
| `sculk-gui` | `sculk-inventory` | State-driven, diff-rendered menus; typed native views. |
| `sculk-hud` | `sculk-presentation` | Render graph with update policies; tab list, nametags and below-name join sidebar and boss bars. |
| `sculk-visual` | `sculk-scenes`, `sculk-effects` | Scene graph over display entities; animation engine; particle shapes. Holograms and nametags become scene nodes and presentation surfaces. |
| `sculk-data` | `sculk-data`, `sculk-data-*`, `sculk-cache`, `sculk-cache-*` | Drivers and caches split from the core; Caffeine and Valkey become backends. |
| `sculk-packets-*` | `sculk-packets-*` | Same names; `PacketGuard` applies to every backend. |
| `sculk-discord`, `sculk-discord-jda` | same | Ported under the 6 lifecycle, error model and testkit. |
| `sculk-web`, `sculk-web-ktor` | same | Documented for the first time. |
| `sculk-bom` | `sculk-bom`, `sculk-catalog` | Version catalog added. |

## Symbols

Format: 5 symbol → 6 symbol, with the behaviour that changed under each table.

### Core

| Sculk 5 | Sculk 6 |
| --- | --- |
| `SculkResult.Failure(message, cause)` | `SculkResult.Failure` becomes a sealed hierarchy (`UnsupportedCapability`, `InvalidConfig`, `NetworkTimeout`, `DatabaseFailure`, `MissingIntegration`, `InvalidResource`, …); `message` remains a sentence. |
| `SculkHandle` | `SculkHandle`, owned by a `ResourceScope`. |
| `SculkScheduler.runSync(entity, task)` and friends | `withEntity(entity) { }`, `withRegion(location) { }`, `withGlobal { }`, `withAsync { }` on the runtime; tick scheduling through `sculk.tasks`. |
| `SculkCoroutineScope.launchMain / launchAsync` | `sculk.scope.launch(sculk.dispatchers.global)` and `.async`; the default dispatcher is no longer async. |
| `SculkTasks.repeating / delayed / cron / debounce / throttle` | Same names on `sculk.tasks`, with entity and region overloads. |
| `MinecraftVersion` | `MinecraftVersion` in `sculk-core`, now aware of the `26.x` format. |

### Platform

| Sculk 5 | Sculk 6 |
| --- | --- |
| `class MyPlugin : SculkPlugin() { override fun setup() }` | `class MyPlugin : SculkPaperPlugin() { override suspend fun start() }` or `Sculk.attach(this)` from any `JavaPlugin`. |
| `+commandSpec` (`unaryPlus`) | `commands { register(spec) }` or `command("name") { }` inside `start()`, before its first suspending call; `spec.gated(gate)` holds back a command that needs what `start()` builds later. |
| `keep(handle)` | Resources are scoped automatically; `scope.own(handle)` for externally created ones. |
| `sculk.events.listen<T> { }` | `events.listen<T> { }` (immediate) and `events.observe<T> { }` (suspending). |

### Text

`sculk-text` → `sculk-text` (package `studio.sculk.text`); dynamic placeholders move to `sculk-placeholders`.

| Sculk 5 | Sculk 6 |
| --- | --- |
| `SculkMessages(theme, …)` | `Text(theme, miniMessage, cacheSize)`, or the shared `Text.DEFAULT`; `Text.withTheme(theme)` for a copy with another theme. |
| `SculkMessages.render(template, "k" to v)` | `Text.render(template, "k" to v)`, or `template.mm("k" to v)` with the default theme. Values may be any type; a `ComponentLike` is inserted as built. |
| `SculkMessages.render(template, extra: TagResolver, …)` | `Text.render(template, resolver)`; combine values with `TagResolver.resolver(resolver, text.placeholders(values))`. Per-viewer values come from a `PlaceholderRegistry` (`sculk-placeholders`). |
| `SculkMessages.render(lines, …)`, `send(audience, lines, …)` | Removed; map each line through `Text.render` or `send`. |
| `SculkMessages.send(audience, template, …)` | `audience.send(template, "k" to v)` (`MessagesKt.send`). |
| `SculkMessages.actionBar(audience, …)` | Removed; `audience.sendActionBar(text.render(…))`, or a HUD action-bar line (`HudBuilder.actionBar`, `sculk-presentation`). |
| `SculkMessages.title(audience, title, subtitle, …)` | `Huds.title(player, title, subtitle, values, times)` and `Huds.clearTitle` (`sculk-presentation`). |
| `SculkMessages.renderItemText` | Removed; `ItemSpec` `name` and `lore` render non-italic unless the template sets italic. |
| `SculkMessages.getTheme()` | `Text.getTheme()` (`text.theme`). |
| `SculkTheme` | `Theme`; `Theme.of("name" to style)`, `Theme.DEFAULT`, `Theme.EMPTY`. |
| `SculkTheme.get`, `getNames` | `Theme.get`, `Theme.getNames` (`names`). |
| `SculkTheme.with(map)` | `Theme.with(name, style)`, one style per call. |
| `SculkTheme.expand(template)` | Removed; `Text.render` expands theme styles itself. |
| `SculkTheme.EMPTY` | `Theme.EMPTY`. |
| `ThemeStyle.Solid(hex)` | `ThemeStyle.Solid(hex, decorations)`, decorations such as `bold` optional. |
| `ThemeStyle.Gradient(hexes)`, `getHexes` | `ThemeStyle.Gradient(colours)`, `getColours`. |
| `ThemeStyle.Shader` | Removed. |
| `ThemeStyle.getSwatchHex` | Removed. |
| `SculkBundles` | `Translations` (`Translations.load(directory, defaultLocale)` or `Translations.load(classLoader, resources, overrides, …)`), and `TranslationFiles` for bundles that reload and register with Adventure. |
| `SculkBundles.template(language, key)` | `Translations.template(key, locale)`. |
| `SculkBundles.component(language or player, key, …)` | `Translations.render(key, locale, "k" to v)`. |
| `SculkBundles.send(player, key, …)` | `audience.sendKey(translations, key, "k" to v)`. |
| `SculkBundles.plural(player, key, count, …)` | `Translations.plural(key, count, locale, …)` or `audience.sendPlural(translations, key, count, …)`; `PluralCategory` names the forms. |
| `SculkBundles.getLanguages` | `Translations.getLocales` (`locales`). |
| `SculkBundles.reload` | `TranslationFiles.reload()`, returning a `SculkResult`. |
| `MinecraftFont.width(text or component)` | `GlyphWidths.DEFAULT.width(…)`. |
| `MinecraftFont.centre(text or component, width)` | `GlyphWidths.centre(component, width)`, returning a `Component`. |
| `MinecraftFont.SPACE_WIDTH` | Removed; `GlyphWidths.width(' ', false)`. |
| `LegacyCodes.present`, `toMiniMessage` | `LegacyText.isLegacy`, `LegacyText.toTemplate`, for a one-shot conversion of stored templates (see [Removed without replacement](#removed-without-replacement)). |

Behaviour:

- 5 accepted `&c` and `§c` colour codes in every template by default; 6 parses MiniMessage only. Convert
  stored text once with `LegacyText.toTemplate`.
- Bundles were YAML files in `lang/<language>.yml` with two plural forms; translations are
  `messages_<language>[_<COUNTRY>].properties` files with CLDR plural categories, falling back from
  `nl_BE` to `nl` to the default locale. `Translations.translator(key)` feeds Adventure's
  `GlobalTranslator`, so `Component.translatable` renders in each viewer's locale.
- A value named like a theme style overrides that style for the render; placeholder names must be
  lower-case letters, digits, `_` or `-`.

### Config

`sculk-config` → `sculk-config` (package `studio.sculk.config`).

| Sculk 5 | Sculk 6 |
| --- | --- |
| `SculkConfig.create(dataFolder, logger)` | Removed; `SculkConfig` is an object. Pass each file's path to `SculkConfig.load`, and `warn = logger::warning` in its options. |
| `config.load<T>()`, `load(serializer)` | `SculkConfig.load<T>(path) { … }` or `load(path, serializer, options)`, returning `SculkResult<ConfigFile<T>>`; read the value from `ConfigFile.value`. |
| `config.reload<T>()` | `ConfigFile.reload()`. |
| `config.save<T>(value)` | `ConfigFile.save(value)`; fails with `ConfigConflict` when the file changed on disk since it was read. |
| `config.onReload<T> { }` | `ConfigFile.onChange { value -> }`, returning a `SculkHandle`. |
| `config.reloadAll()` | Removed; call `reload()` on each `ConfigFile`. |
| `config.watch(dispatch)` | `ConfigFile.watch(scope, debounce, context) { failure -> }`; the scope owns the watcher, listeners run in `context`. |
| `config.violations<T>()` | Removed; `ConfigOptions.validate { value -> ensure(…) }` (`Violations.ensure`) runs on every load, reload and save. |
| `config.migrations<T> { from(1).to(2) { … } }` (`ConfigMigrationBuilder`, `ConfigMigrationFrom`) | `ConfigOptions.version = 2` and `migration(from = 1) { … }` (`MigrationBuilder`), one step per version. |
| `ConfigDocument.rename`, `remove`, `set` | `MigrationBuilder.rename`, `remove`, `set` (the value as YAML text). |
| `ConfigDocument.get`, `default` | Removed; keys the file lacks are added from the type's defaults on every load. |
| `@ConfigFile(name, revision)` | Removed; the path is passed to `load` and `ConfigOptions.version` is written as `config-version` (`SculkConfig.VERSION_KEY`). `ConfigFile` is now the loaded-file handle. |
| `@Comment(lines)` | `@Comment(lines)`. |
| `@Min(value)`, `@Max(value)` | `@Range(min, max)` for integers, `@DecimalRange(min, max)` for decimals. |
| `@NotEmpty` | `@NotBlank`. |

Behaviour:

- A value outside `@Range` or a blank `@NotBlank` string fails the load with an `InvalidConfig` naming the
  file, line and key; in 5 the constraints were warnings. Unknown keys are reported once with the key
  most likely meant, or fail the load with `strict = true`.
- A raised `revision` regenerated the file after a `.bak` copy; a raised `version` runs the migrations
  on the file's own tree, keeping comments and unknown keys, after a backup.
- Reload is transactional: a failed reload keeps the old value. `SculkConfig.plan` and `ConfigFile.plan`
  preview what a load would change without writing.
- `${NAME}` and `${NAME:-default}` resolve from the environment (`ConfigOptions.environment`); `$${NAME}`
  is literal.

### Registry

`sculk-series` → `sculk-registry` (package `studio.sculk.registry`), keyed by Paper's `RegistryKey`.

| Sculk 5 | Sculk 6 |
| --- | --- |
| `SculkSeries.material(name)` | `Registries.parse(RegistryKey.ITEM, name)` or `RegistryKey.BLOCK`, returning a `SculkResult`; `ItemRef.parse(name)` (`sculk-items`) for an item that may be custom. |
| `SculkSeries.enchantment(name)` | `Registries.parse(RegistryKey.ENCHANTMENT, name)`. |
| `SculkSeries.entityType(name)` | `Registries.parse(RegistryKey.ENTITY_TYPE, name)`. |
| `SculkSeries.biome(name)` | `Registries.parse(RegistryKey.BIOME, name)`. |
| `SculkSeries.particle(name)` | `Registries.parse(RegistryKey.PARTICLE_TYPE, name)`. |
| `SculkSeries.potionEffect(name)` | `Registries.parse(RegistryKey.MOB_EFFECT, name)`. |
| `SculkSeries.sound(name)` | `Registries.parse(RegistryKey.SOUND_EVENT, name)`; `SoundEventRef` for a sound that may be a resource-pack one. |
| `SculkSeries.requireMaterial`, `requireEnchantment`, `requireEntityType`, `requireBiome`, `requireParticle`, `requirePotionEffect`, `requireSound` | `Registries.parse(…)` and handle the `UnknownEntry` failure, which carries the closest names; `getOrThrow()` where a miss is a programmer error. |
| `SculkSeries.lookup(type, name)` | `Registries.parse(registryKey, name)` for any registry; `Registries.get(registryKey, key)` for an exact key. |
| `SculkSeries.materialKeys`, `enchantmentKeys`, `potionEffectKeys`, `soundKeys` | `Registries.names(registryKey).keys`; `Registries.suggest(registryKey, prefix)` for completions. |
| `SculkSeries.validateKeys(…)`, `SeriesValidationReport`, `SeriesMissingKey` | `RegistryEntrySet.parse(registryKey, names)` then `resolve()`, which fails listing every entry and tag the server does not have; entries may also be `#tags` and `!exclusions`. |
| `SculkSeries.register(type, resolver)` | Removed; aliases for renamed entries are built in (`Registries.aliases`, `RegistryAlias`). |
| `SculkSeries.difficulty(name)`, `gameMode(name)` | Removed; `Difficulty` and `GameMode` are enums, not registries. Commands read them with `CommandBuilder.enum<…>(name)`, or `gameMode(name)` from `sculk-commands-paper`. |
| `SculkBlocksKt` helpers (`SCULK_BLOCKS`, `isSculkBlock`, `sculkSensorAt`, …) | Removed (see [Removed without replacement](#removed-without-replacement)). |

Behaviour:

- Lookups return a `SculkResult` instead of null. `UnknownEntry` names the registry, the text received
  and the closest names; a key renamed on another supported version follows its alias
  (`minecraft:chain` finds `minecraft:iron_chain` on 26.3).
- `parse` reads keys, bare paths, any case, spaces or dashes, Bukkit constants (`DIAMOND_SWORD`) and old
  Bukkit names (`INCREASE_DAMAGE`).
- A miss is no longer memoised forever; tags are read live, so a datapack reload is seen.

### Items

`sculk-items` → `sculk-items` (packages `studio.sculk.item` and `studio.sculk.pdc`).

| Sculk 5 | Sculk 6 |
| --- | --- |
| `item(Material) { }` returning an `ItemStack` | `item(Material) { }` (`Items.item`) returning an immutable `ItemSpec`; `spec.create()` makes the stack. `ItemSpec.builder(type)` is the same builder without the DSL. |
| `item(name: String) { }`, `item(messages, …) { }` | Removed; read the name with `ItemRef.parse` or `Registries.parse(RegistryKey.ITEM, …)`, and pass a `Text` to `ItemSpec.create(text, resolver)` for another theme. |
| `ItemBuilder` | `ItemSpecBuilder`, the receiver of `item { }`. |
| `ItemBuilder.material`, `amount` | `ItemSpecBuilder.type`, `amount` (properties). |
| `ItemBuilder.itemName(template)` | `ItemSpecBuilder.name` (the `item_name` component), a MiniMessage template. |
| `ItemBuilder.name(template or component)` | `ItemSpecBuilder.customName` (the anvil `custom_name`), a template; `name` covers most uses. |
| `ItemBuilder.lore(…)` | `ItemSpecBuilder.lore(vararg)` appends, `lore(list)` replaces; templates only. |
| Placeholder pairs on `name`, `itemName` | `ItemSpecBuilder.value(key, value)`, rendered unparsed into `name` and `lore`. |
| `ItemBuilder.enchant(enchantment or key string, level)` | `ItemSpecBuilder.enchant(enchantment or Key, level)`; `storeEnchantment` for books. |
| `ItemBuilder.glint`, `unbreakable`, `rarity`, `maxStackSize`, `maxDamage`, `damage`, `model` | Properties of the same names on `ItemSpecBuilder`; `model` takes a `Key`. |
| `ItemBuilder.customModelData(int)` | `ItemSpecBuilder.customModel = CustomModel(floats = listOf(…))`, with flags, strings and colours. |
| `ItemBuilder.food(nutrition, saturation, canAlwaysEat)` | `ItemSpecBuilder.food = Food(nutrition, saturation, canAlwaysEat)`, with a `consumable`. |
| `ItemBuilder.hideVanillaTooltip()` | `ItemSpecBuilder.hide(TooltipPart.ENCHANTMENTS, TooltipPart.ATTRIBUTES, TooltipPart.UNBREAKABLE, …)`; `hideTooltip = true` hides the whole tooltip. |
| `ItemBuilder.component(type[, value])`, `unsetComponent(type)` | `ItemSpecBuilder.component(type[, value])`, `remove(type)`. |
| `ItemBuilder.pdc(key, value)` (all overloads) | `ItemSpecBuilder.data(PdcKey(key, PdcCodec.INT), value)`; `PdcCodec` has the primitive codecs plus `UUID`, `LOCATION`, `ITEM_STACK`, `enum` and `serializable`. On a stack or any holder: `read(pdcKey)`, `write(pdcKey, value)`, `remove(pdcKey)` (`PdcKeyKt`). |
| `ItemBuilder.meta { }` | Removed; every property is a data component, and `ItemSpec.from(stack)` imports an existing stack. |
| `ItemBuilder.build()` | `ItemSpecBuilder.build()` returns an `ItemSpec`; `ItemSpec.create()` returns the `ItemStack`. |
| `ItemKeys.of(name)`, `ItemKeys.DEFAULT_NAMESPACE` | Removed; use `NamespacedKey(plugin, name)` inside a `PdcKey`. |
| `skull { owner(…) }`, `SkullItemBuilder` | `item(Material.PLAYER_HEAD) { profile = Profile(name, uuid, texture) }`; `Heads.parse(text)` reads a name, UUID, skin URL or Base64 texture; `HeadResolver.resolve` looks a profile up. |
| `ItemDescriptor` and its serializer | `ItemConfig.serializer` (and `ItemConfig.serializers` for `@Contextual`), reading `ItemSpec` from configuration. |
| `ItemDescriptor.toItemStack(messages)` | `ItemConfig.read(map)` then `ItemSpec.create()`. |
| `ItemStack.toDescriptor()` | `ItemSpec.from(stack)` then `ItemConfig.write(spec)`. |
| `Player.giveOrDrop(stacks)`, `ItemDeliveryResult` | `Inventories.give(player, stack)` or `give(player, spec, amount)`, returning the number dropped at the player's feet. |
| `Dyes.nearest(colour)` | Removed. |

Behaviour:

- A spec is a value: it can be a constant, built without a server, and created many times. `with { }`
  returns a changed copy.
- `name`, `customName` and `lore` are templates; values enter only through `value(…)`, so `<red>` in a
  value is printed. Lore is not italic unless the template says so, as 5's `renderItemText` did.
- `ItemConfig` reads XSeries `XItemStack` keys too, and any material name `Registries.parse` reads.
- `food` alone does not make an item edible: it needs a `consumable` as well.
- `read(pdcKey)` returns a `SculkResult`: null when nothing is stored, a failure when the stored value is not a valid `T`. An entity, block or chunk is read on the thread that owns it.

### Commands

`sculk-commands` (neutral, no Brigadier) with `sculk-commands-paper` (`studio.sculk.command.paper`) for Paper sources and Paper argument types.

| Sculk 5 | Sculk 6 |
| --- | --- |
| `command(name) { }` (`CommandSpecKt`) | `command(name, vararg aliases) { }` (`CommandBuilderKt`), returning a `CommandSpec`. |
| `+spec` in `SculkPlugin.setup()` | `commands(runtime).register(spec)` (`PaperCommandsKt.commands`, `PaperCommands.register`). |
| `CommandBuilder.aliases` | The `aliases` of `command(name, vararg aliases)` or `literal(name, vararg aliases)`. |
| `CommandBuilder.description`, `permission` | Same properties; `permission(PermissionCheck)` and `requires { }` for other checks. |
| `CommandBuilder.sub(name) { }` | `literal(name, vararg aliases) { }`. |
| `CommandBuilder.child(spec)` | Removed; declare the branch with `literal` inside the parent. |
| `CommandBuilder.executes { }`, `player { }`, `console { }` | `executes { }`, `player { }`, `console { }`, and `entity { }` for any entity sender. |
| `CommandBuilder.middleware { }` | `use(CommandMiddleware)`. |
| `CommandBuilder.cooldown(java.time.Duration)` | `cooldown(kotlin.time.Duration, vararg per, bypass, store)`, a `Cooldown` middleware; `rateLimit(...)` and `confirm(window)` are new. |
| `CommandBuilder.argument(name, parser, optional)` | `argument(name, ArgumentType)` returns an `ArgumentRef`; `optional(ref)`, `optional(ref, default)` or `optional(ref) { }` replaces the `optional` flag. |
| `int`, `long`, `double`, `boolean`, `string`, `greedy`, `uuid`, `duration`, `choice` | `integer`, `long`, `double`, `boolean`, `string`/`word`, `greedy`, `uuid`, `duration`, `choice`, each returning an `ArgumentRef`; `amount`, `key` and `flag` are new. |
| `CommandBuilder.enum(name, class)` | `argument(name, Arguments.enum(values))`. |
| `CommandBuilder.player(name)` | `onlinePlayer(name)` (Paper), or `onlinePlayers`, `entity`, `entities`. |
| `CommandBuilder.playerName(name)`, `PlayerNameParser` | `playerProfiles(name)` (Paper), or `word(name)` with `suggests`. |
| `CommandBuilder.material(name)` | `registryEntry(name, RegistryKey.ITEM)` or `itemStack(name)` (Paper). |
| `CommandBuilder.world(name)` | `world(name)` (Paper). |
| `Argument` | `ArgumentRef`; its usage text is in `HelpArgument`. |
| `ArgumentParser` (`parse`, `suggest`, `typeName`) | `ArgumentType` (`parse(text, source): SculkResult`, `suggest(Suggestions)`, `expected`, `shape`). |
| `CommandContext.argument<T>(name)`, `argumentOrNull`, `has` | `ctx[ref]` (`get(ArgumentRef)`), with an `optional` ref for absence, and `isPresent(ref)`. |
| `CommandContext.sender` | `source` (`CommandSource`), `source.platformSender`; `stack` on Paper. |
| `CommandContext.player` | `player` inside a `player { }` body (`PlayerContext.player`), `playerOrNull` elsewhere (Paper). |
| `CommandContext.reply(template, values)` | `reply(template, values)`, or `reply(Component)`; `fail(template, values)` stops with a message; `success(..., informAdmins)` (Paper) can also inform operators. |
| `CommandContext.title`, `actionBar` | Removed; send through `source.audience`. |
| `CommandContext.messages` (`SculkMessages`) | `text` (`Text`) and `messages` (`CommandMessages`). |
| `CommandSpec` fields (`arguments`, `children`, `*Executor`, `middleware`, `cooldown`) | `CommandSpec.root`, a `CommandNode` tree (`CommandNode.Literal`, `CommandNode.Argument`, `CommandExecutor`). |
| `CommandSpec.usage`, `usageAt`, `flatten`, `child` | `CommandSpec.usage`, `help`, `tree`; `CommandDispatcher.usage` for a dispatcher. |
| `CommandText` | `CommandMessages` (`CommandMessages.DEFAULT`, `CommandMessages.translated`). |
| `CommandCooldowns` (`tryUse`, `remaining`, `forget`, `clear`) | The `cooldown` middleware for commands; `Cooldowns` in `sculk-core` (`tryUse`, `remaining`, `reset`, `clear`) for your own keys. |
| `HelpCommand`, `CommandHelp`, `CommandHelp.Entry`, `CommandHelp.Line`, `HelpText` | `help(pageSize)` on the builder; `CommandHelp.page` and `entry` render `HelpEntry` rows; the help text lives in `CommandMessages` (`helpHeader`, `helpEntry`, …). |

Behaviour:

- Arguments are typed refs, not names looked up at run time; a mistyped name is a compile error.
- A bad argument answers with `CommandResult.InvalidArgument`, which points at the position in the input; an
  unknown command suggests the closest one (`didYouMean`).
- Messages default to translation keys under `CommandMessages.KEY_PREFIX` and answer in the sender's locale.
- The same `CommandSpec` registers on Velocity through `sculk-commands-velocity`.

### Inventory

`sculk-gui` → `sculk-inventory` (`studio.sculk.inventory`).

| Sculk 5 | Sculk 6 |
| --- | --- |
| `gui(title) { }` → `Gui` | `menu(MenuLayout) { title(...); render { } }` or `statelessMenu(layout) { }` → `MenuSpec<S>`. |
| `GuiBuilder.size`, `type` (`InventoryType`) | `MenuLayout.chest(rows)`, `MenuLayout.HOPPER`, `MenuLayout.DISPENSER`; `openWorkstation(Workstation)` for anvils, looms and other workstations. |
| `GuiBuilder.item(slot) { }`, `items(slots) { }` | `slot(index, ItemSpec) { onClick }` and `slot(indices, ItemSpec) { }` inside `render { }` (`MenuRender`). |
| `GuiBuilder.fill(material)`, `border(material)`, `border(material, GuiBorderStyle, …)` | `fill(ItemSpec)`, `border(ItemSpec)`; other shapes through `slots` (`Slots.border`, `inner`, `row`, `column`, `marked`) or `pattern(...)` with `ingredient`. |
| `GuiBorderStyle`, `GuiSlots` (`horizontalBorder`, `outerRing`, `row`) | `Slots` (`border`, `inner`, `row`, `column`, `all`), read from `MenuRender.slots`. |
| `GuiBuilder.pagination { }`, `PaginationBuilder`, `PaginationConfig` | `MenuRender.paginate(items, slots, page, …)` returning a `Page`, and `pager(page, …)` for the buttons; `scroll(...)` with `Scroll` for scrolling lists. |
| `GuiBuilder.onOpen` | Removed; do the work before `Menus.show`, or in the first `render`. |
| `GuiBuilder.onClose` | `MenuBuilder.onClose { }`. |
| `Gui` (`items`, `size`, `title`, `type`, handlers) | `MenuSpec` (`layout`, `allowPlayerInventory`); the content is the `render` function. |
| `GuiItem`, `GuiItemBuilder` (`material`, `name`, `lore`, `amount`, `glow`, `customModelData`, `enchantment`, `stack`, `describe`) | An `ItemSpec` from `sculk-items`, passed to `slot`. |
| `GuiItemBuilder.onClick`, `onLeftClick`, `onRightClick`, `onShiftClick` | One `onClick` on `slot`; branch on `MenuClick.click` (`ClickType`). |
| `GuiItemBuilder.animate`, `GuiAnimation`, `GuiAnimationBuilder` | `MenuRender.animate(slot, frames, everyTicks)` with `MenuBuilder.tickEvery(ticks)`. |
| `GuiItemBuilder.dynamicContent` | Read the value in `render { }`: `update { }` redraws what changed, `redraw()` draws the same state again, `refresh()` rebuilds every item. |
| `GuiItemBuilder.interactive(true)` | `input(...)` returning a `MenuInput`, read with `MenuClick.items(input)` or `take(input)`. |
| `GuiContext` (`player`, `slot`, `clickType`, `close`, `open`) | `MenuClick` (`player`, `slot`, `click`, `close`, `show`, `push`, `back`, `forward`). |
| `GuiContext.event` | Removed; the menu is locked, so nothing enters or leaves it except through its handlers. |
| `GuiContext.nextPage`, `previousPage` | `update { state.copy(page = …) }`; the page number is part of the menu state. |
| `GuiContext.reply`, `title`, `actionBar`, `messages` | Removed; send through the player (`MenuClick.player`), with `MenuBuilder.text` for rendering. |
| `GuiState` (`get`, `set`, `contains`, `clear`) | The typed state `S` of `menu<S>`, read as `state` and changed with `update { }`. |
| `GuiSession` (`refresh`, `refreshAll`, `renderSlot`, `setPage`, `setEntries`, `openGui`, `close`, `isClosed`) | `MenuSession` (`update`, `refresh`, `redraw`, `close`, `isOpen`, `state`). |
| `MenuRegistry.open(gui, player)` | `Menus(runtime).show(player, spec, state)` → `MenuSession`. |
| `MenuRegistry.sessionFor(player)` | `Menus.open` (the sessions currently shown). |
| `confirmMenu(title) { confirm { }; cancel { } }`, `ConfirmMenuBuilder` | `menus.confirm(player, title, values) { }`, a suspending call whose result says what was picked; `pickOne` and `pickAmount` are new. |

Behaviour:

- A menu is a function of its state: `update { }` changes the state and only the slots whose item changed are
  sent again.
- `show` replaces the menu the player has open; `push` keeps it, so `back` returns to it.
- Anvil text, sign and trade prompts are new (`textPrompt`, `signPrompt`, `tradeMenu`, `Menus.ask`).

### Presentation

`sculk-hud` → `sculk-presentation` (`studio.sculk.presentation`); HUD placeholders → `sculk-placeholders` (`studio.sculk.placeholder`).

| Sculk 5 | Sculk 6 |
| --- | --- |
| `HudService` | `Huds(runtime, placeholders, text)` → `Huds`; a HUD is a `HudLayout` built with `hud { }` and shown with `Huds.show(player, layout)` → `SculkResult<PlayerHud>`. |
| `HudService.start()`, `close()`, `forget(player)` | Removed; `Huds` is owned by the runtime's scope and drops a player's HUD when they leave. `PlayerHud.close()` ends one HUD. |
| `HudService.sidebar(player, title) { rows }`, `Sidebar` (`title`, `lines`, `show`, `hide`) | `HudBuilder.sidebar(title, lines, …)` in the layout; `SidebarSection` with `Huds.section(...)` for lines several modules share. |
| `HudService.clearSidebar(player)` | Show a layout without a sidebar, or `Huds.hide(player)` to turn the HUD off. |
| `HudRow` (`template`, `values`) | `SidebarLine` (`text`, `number`) in the layout; values come from placeholders. |
| `HudService.bossBar(player, BossBar)`, `clearBossBar` | `HudBuilder.bar(id, title, color, overlay, progress, update)` (`Surface.Bar`). |
| `HudService.tabList(player, header, footer)` | `HudBuilder.tabList(header, footer, update)` (`Surface.TabList`); `TabListEntries` for names and order. |
| `HudService.actionBar(player, template, priority, ticks, values)` | `HudBuilder.actionBar(template, update)` (`Surface.ActionBar`). |
| `ActionBarPriority` | Removed; one action bar per layout, and `hudRules { }` picks the layout by `priority`, permission and world. |
| `HudService.placeholders`, `Placeholders` (`register`, `unregister`, `resolve`, `names`) | `PlaceholderRegistry` (`audience`, `global`, `relational` and their `*Async` forms, each returning a `SculkPlaceholder` handle to close; `registered`; `resolver(audience)`). |

Behaviour:

- A surface redraws by its `Update` policy (`Update.OnChange`, `Update.Every(ticks)`, `Update.Manual`), and a
  placeholder by its `Refresh`; a change re-renders only the lines that read it.
- Nametags and below-name text are layout surfaces too (`HudBuilder.nametag`, `belowName`).
- Titles (`Huds.title`), books (`Books`) and toasts (`Toasts`) are new and belong to no HUD.
- `Huds.hide(player)` is remembered across rejoins and restarts until `unhide`.

### Scenes and effects

`sculk-visual` → `sculk-scenes` (`studio.sculk.scene`) for display entities and `sculk-effects` (`studio.sculk.effect`) for particles and sounds.

| Sculk 5 | Sculk 6 |
| --- | --- |
| `HologramService` | `Scenes(runtime, placeholders, text, texts)` → `Scenes`. |
| `HologramService.create(location, lines, options)` → `Hologram` | `scenes.spawn(scene { lines(id, lines) }, Anchor.at(location), Visibility.Everyone)` → `SculkResult<Scene>`. |
| `HologramService.available` | The `SculkResult` of `spawn`, which fails with `UnsupportedCapability` when the scene cannot be shown. |
| `Hologram.setLines(lines)` | `Scene.update(spec)`, which sends only what differs; `refresh(id)` re-renders a value that changed without a placeholder signalling it. |
| `Hologram.teleport(location)` | `Scene.move(Anchor.at(location))`; `Anchor.following(entity)` keeps it on an entity. |
| `Hologram.remove()`, `HologramService.close()` | `Scene.close()`; every scene also closes with its scope. |
| `HologramOptions` (`billboard`, `backgroundArgb`, `lineWidthPixels`, `seeThrough`, `shadowed`, `scale`, `viewRangeBlocks`, `yOffset`) | `TextNodeBuilder` (`background`, `lineWidth`, `seeThrough`, `shadow`) and `DisplayBuilder` (`billboard`, `transform`, `viewRange`), set in the node's block; the offset is an argument of `lines`/`text`. |
| `Nametags` (`show`, `hide`, `describe`, `reset`, `start`), `NametagStyle` | A scene of `lines` spawned with `Anchor.following(player)`, or the `nametag` and `belowName` surfaces of a HUD layout (`sculk-presentation`). |
| `particle(type) { }`, `ParticleBuilder` (`count`, `offset*`, `speed`, `receivers`, `spawn`) | `ParticleSpec.of(particle)` (and `dust`, `colored`, `block`, `item`, …) in an `emitter(shape, particle) { }`, played with `Effects.emit(spec, Origin.at(location), viewers)`. |
| `ParticleEffectDescriptor` (`particle`, `count`, `offset*`, `speed`, `spawn`) | `ParticleSpec` (`count`, `spread`, `speed`, `ParticleSpec.parse(text)` for configuration). |
| `sound(sound) { }`, `SoundBuilder` (`of`, `ofKey`, `volume`, `pitch`, `playTo`, `playAt`) | `SoundCue.of(Sound)` or `soundCue { at(tick, sound) }`, played with `Effects.play(cue, player)` or `play(cue, origin, viewers)`. |
| `SoundEffectDescriptor` (`sound`, `volume`, `pitch`, `playAt`) | `SoundCue.parse(text)` for configuration, played as above. |
| `timeline { at(tick) { }; loop }`, `AnimationTimeline`, `TimelineBuilder` | `track { at(tick, value) }` with `Loop`, applied to a scene node with `Scene.animate(node, track)`; plain timed steps run in a coroutine with `delay`. |
| `sequence { step { }; delay(ticks) }`, `AnimationSequence`, `SequenceBuilder` | Removed; a coroutine on `sculk.scope` with `delay`, or `sculk.tasks` (Core table). |

Behaviour:

- Scene text is a template with placeholders. Per-viewer text shown to everyone needs the `ViewerTexts` of
  `sculk-scenes-packets`; without it `spawn` fails with `UnsupportedCapability` and shows nothing.
- Particle output is metered per player by a `VisualBudget` (`Effects.budget`, `remainingBudget`); a frame over
  budget is thinned evenly over its shape instead of flooding clients.
- Scenes can take clicks (`interaction` nodes, `Scene.onClick`) and be read from configuration (`sceneFrom`).

### Data

5's `sculk-data` splits into `sculk-data` with one driver module per engine (`sculk-data-sqlite`, `-mysql`,
`-mariadb`, `-postgres`), `sculk-cache` with `sculk-cache-caffeine` and `sculk-cache-valkey`, and `sculk-valkey` for the
connection. Packages: `studio.sculk.data`, `studio.sculk.data.<engine>`, `studio.sculk.cache`, `studio.sculk.valkey`.

| Sculk 5 | Sculk 6 |
| --- | --- |
| `SculkData` | `Database`, opened with `Database.open(scope, settings)` (or `openAsync` from Java), returning `SculkResult<Database>`. |
| `StorageSettings`, `RemoteSettings` | `DatabaseConfig` (the `@Serializable` file form, with `PoolConfig`) and its `toSettings(dataPath, Sqlite, MySql, ...)`, giving `DatabaseSettings`. |
| `SqlDialect.SQLITE`, `MYSQL`, `POSTGRES`, `SqlDialect.of(name)` | The driver objects `Sqlite`, `MySql`, `MariaDb`, `Postgres` (each a `DatabaseDriver` with its `Dialect`); `Sqlite.file(path)` and `MySql.server(...)` build settings directly. `DatabaseEngine` names the engine. |
| `SculkData.backend`, `SculkData.dialect` | `DatabaseSettings.driver` (`engine`, `dialect`); `Database.name`. |
| `SculkData.repository<T, ID>()` | `Database.repository<T, K>(table)`, suspending, returning `SculkResult<Repository<T, K>>`. |
| `SculkData.transaction { connection -> }` | `Database.transaction { }` around repository calls, with `TransactionOptions` (isolation, read-only, retry, timeout); `Database.connection { connection -> }` for raw JDBC. |
| `SculkRepository` | `Repository`. |
| `SculkRepository.find(id)` | `Repository.findById(id)`. |
| `SculkRepository.save(entity)`, `saveAll` | `Repository.upsert(entity)`, `upsertAll`; `insert` and `insertAll` when the row must be new; `insertAndGetKey` for a `@GeneratedKey`. |
| `SculkRepository.delete(id)` | `Repository.deleteById(id)`. |
| `SculkRepository.deleteWhere { }` | `Repository.delete(condition)`. |
| `SculkRepository.exists(id)` | `Repository.exists(condition)`, or `findById(id) != null`. |
| `SculkRepository.findAll`, `count` | `Repository.findAll`, `count(condition)`. |
| `SculkRepository.query { }`, `findFirst { }`, `topBy(...)` | `Repository.select(Query.where(condition).orderBy(...).limit(n))`; `forEachPage` for large reads. |
| `Query` (`eq`, `notEq`, `greaterThan`, `lessThan`, `atLeast`, `atMost`, `isIn`, `like`, `orderBy`, `orderByDescending`, `take`, `skip`) | `Field` conditions: `field(Account::balance) gt 10` with `eq`, `ne`, `gt`, `lt`, `ge`, `le`, `isIn`, `like`, `isNull`, combined with `and` / `or`; `Query.orderBy(field.ascending())`, `limit`, `offset`, `forUpdate`. |
| `Condition` (`And`, `Or`, `Compare`, `In`) | `Condition`, built only through `Field` and `and` / `or`. |
| `@Id` | `@Id`; `@GeneratedKey` for a database-assigned key. |
| `@Table(name)` | The `table` argument of `Database.repository`. |
| `@Column(name)` | `@SerialName` on the property. |
| `@Index` | Removed; create it with a `MigrationScript` run by `Database.migrate`. |
| `@Json`, `SqlType.JSON` | Removed; a column holds a boolean, number, string or enum, or a value class over one. Nested data goes in its own table. |
| `SqlType` | `ColumnType`. |
| `UuidSerializer`, `InstantSerializer` | Removed; store a UUID as a `String` key and an instant as a `Long`. |
| `TableSchema`, `ColumnSchema` | Removed from the public API. |
| `WriteBehindStore` | Removed. |
| `SculkCache`, `cached(repository, ...)` | `Cache.open(scope, CacheSettings(...))` (or `Cache.openCaffeine` from `sculk-cache-caffeine`) with `withLoader { key -> repository.findById(key) }`, giving a `LoadingCache`. |
| `SculkCache.find`, `findOrCreate`, `peek`, `forget`, `clear`, `size` | `LoadingCache.get`, `getIfPresent`, `put`, `invalidate`, `invalidateAll`, `estimatedSize`; `stats()`. |
| `RedisCache.create(...)`, `RedisCache.using(...)` | `ValkeyCaches.open(scope, connection, CacheSigning.of(secret))`, then `caches.cache(name, settings, keySerializer, valueSerializer)`. |
| `RedisBackend`, `LettuceRedisBackend` | `ValkeyConnection.open(scope, ValkeySettings(...))` from `sculk-valkey`. |

Behaviour:

- Every repository call is `suspend` and returns `SculkResult`, failing with a `DatabaseFailure` (`ConnectionFailed`,
  `ConstraintViolated`, `Conflict`, `QueryFailed`, `MigrationRefused`, `SchemaDrift`); 5 ran DDL and the first
  connection synchronously on first use.
- Tables are still created and widened additively; anything else, such as a rename or an index, is a versioned
  `MigrationScript` with history and checksums.
- `Repository.update(condition, field setTo value, field plus delta)` changes rows in place without reading them.
- A transaction can retry on a serialization conflict (`TransactionRetry`) and is bounded by a timeout.
- Valkey cache entries are signed with `CacheSigning` unless explicitly `unsafeUnsigned`, and invalidations reach the
  other servers' local copies.
- A database or cache belongs to the scope it was opened in and closes with it. Tests use `FakeDatabase`
  (`studio.sculk.data.testing`).

### Packets

`sculk-packets-api`, `sculk-packets-packetevents` and `sculk-packets-protocollib` keep their names; the package
`studio.sculk.packets` becomes `studio.sculk.packet`. `PacketDebugService` is listed under
[Removed without replacement](#removed-without-replacement).

| Sculk 5 | Sculk 6 |
| --- | --- |
| `SculkPacketServices.create(plugin, scheduler, config)` | `packets(runtime, backends)`, returning `SculkResult<Packets>`; one engine per runtime, closed with it. |
| `SculkPacketService` | `Packets`. |
| `PacketServiceConfig`, `PacketBackendMode` | The `backends` argument of `packets`: class names, by default `PacketBackends.DEFAULT`. |
| `PacketBackend.PacketEvents`, `PacketBackend.ProtocolLib` | `PacketBackends.PACKETEVENTS`, `PacketBackends.PROTOCOLLIB`; `Packets.backend` names the one in use. |
| `SculkPacketServiceProvider`, `AbstractPacketService`, `PacketEventsPacketServiceProvider`, `ProtocolLibPacketServiceProvider` | Removed from the public API; the backend modules are found by class name. |
| `SculkPacketService.listen(direction, key, priority) { }` | `Packets.guard(type, priority) { }` to cancel or rewrite, `Packets.observe(type) { }` to read; both return a `PacketHandle`. `guardEntities` for packets about particular entities. |
| `PacketKey` | `PacketType`, typed: `PacketType.ENTITY_METADATA`, `SPAWN_ENTITY`, `INTERACT_ENTITY`, `SCOREBOARD_TEAM`, … |
| `SculkPacket` | `Packet`, split into `ClientboundPacket` and `ServerboundPacket`, one data class per type (`EntityMetadata`, `SpawnEntity`, `PlayerInfoAdd`, …). |
| `PacketContext` (`cancel`, `markChanged`, `packetAs`) | `GuardedPacket` (`cancelled`, `packet`, replaced for a `rewritable` type); `ObservedPacket` (`viewer`, `packet`, `cancelled`) for observers. |
| `PacketContext.runSync { }` | Removed; hand world work to the owner's context (`withEntity`, `withRegion`). |
| `PacketEventsEvent`, `PacketEventsPacket`, `ProtocolLibPacket` | Removed; handlers get Sculk's typed packets, never backend wrappers. |
| `SculkPacketService.send(player, packet)` | `Packets.send(viewer, packet, silently)` with the viewer's UUID; `canSend(type)` says what the backend can build. |
| `PacketDirection.Clientbound`, `Serverbound` | `PacketDirection.CLIENTBOUND`, `SERVERBOUND`. |
| `PacketPriority.Lowest` … `Highest` | `PacketPriority.LOWEST` … `HIGHEST`. |
| `PacketPriority.Monitor` | `Packets.observe`. |
| `SculkPacketService.virtualEntities`, `VirtualEntityService` | `Packets.entities(scope)`, a `VirtualEntities` owned by the scope. |
| `VirtualEntityService.reserveEntityId`, `spawnTextDisplay`, `teleport`, `updateTextDisplay`, `despawn` | `VirtualEntities.spawn(...)` returns a `VirtualEntity` with its id; `move`, `update(values)`, `show(viewer)`, `hide(viewer)`, `close`. |
| `VirtualEntityService.mount` | Removed. |
| `UnavailableVirtualEntityService` | Removed; `packets` fails with `UnsupportedCapability` when no backend runs. |
| `TextDisplayStyle` | `EntityValues` with `EntityField.TEXT` and `EntityField.BILLBOARD`; for full text displays use `sculk-scenes`. |
| `Billboard` | `Billboard`, same constants. |
| `SculkPacketService.clientBlocks`, `ClientBlockService` (`set`, `setAll`, `reset`, `resetAll`) | `Packets.blocks(scope)`, a `ClientBlocks` (`set`, `find`, `clear`) owned by the scope. |
| `ClientBlockService.preview` | Removed; `ClientBlocks.set`, then `clear`. |
| `ClientBlockService.onDig`, `onUse`, `acknowledge`, `ClientBlockBackend`, `ClientBlockContext`, `BlockDigContext`, `BlockUseContext`, `BlockDigAction` | Removed. |

Behaviour:

- Handlers run on the connection's network thread, never a tick thread, on every backend.
- A guard that throws is contained (`GuardFailure.PASS` or `DROP`) and detached after `maxFailures` failures in a row.
- An observer or guard of a type the backend does not decode is logged and returned inactive; over ProtocolLib that
  is `TELEPORT_ENTITY`.
- Everything a scope registers or spawns is removed when the scope closes.

### Discord

`sculk-discord` and `sculk-discord-jda` keep their names. The subpackages `command`, `interaction`, `message` and
`webhook` fold into `studio.sculk.discord`; the JDA backend is `studio.sculk.discord.jda`. 6 covers sending, webhooks,
application commands and interactions; gateway events and guild moderation are left to JDA itself.

| Sculk 5 | Sculk 6 |
| --- | --- |
| `SculkDiscord.create(config, scope, ...)`, `DiscordGateway.connect()` | `DiscordBot.open(scope, JdaBackend(token, intents))`, suspending, returning `SculkResult<DiscordBot>`; the bot logs out when the scope closes. |
| `SculkDiscord.discover(...)`, `DiscordGatewayProvider` | Removed; pass the backend: `JdaBackend` from `sculk-discord-jda`, or `FakeDiscord` from `sculk-testkit` in tests. |
| `SculkDiscord.disabled(reason)`, `GatewayState` | Removed; `DiscordBot.open` fails with `DiscordFailure.Unreachable`, and calls after close fail with `SculkFailure.Closed`. |
| `BotConfig` (`token`, `intents`, `commandGuilds`, `cacheAllMembers`) | `JdaBackend(token, intents, connectTimeout, configure)`; the guild goes to `registerCommands(commands, guildId)`. |
| `Intent` | JDA's `GatewayIntent`, passed to `JdaBackend`; none are needed for commands and components. |
| `DiscordGateway.send(channel, message)`, `edit`, `channelExists` | `DiscordBot.send(channelId, message)`, `edit(channelId, messageId, message)`, `channel(id)`, returning `SculkResult<SentMessage>` or `ChannelInfo`. |
| `DiscordGateway.sendText(channel, text, mentions)` | `DiscordBot.send(channelId, componentsMessage { text(...) })`, or a `ClassicMessage`. |
| `DiscordGateway.delete`, `react`, `sendTyping`, `presence`, `Presence` | Removed; use JDA through `JdaBackend(configure = { builder -> ... })`. |
| `DiscordGateway.onMessage`, `onMessageEdit`, `onMessageDelete`, `onMemberChange`, `DiscordChatMessage`, `DeletedMessage`, `MemberChange`, `ReplyContext` | Removed; register a JDA listener through `JdaBackend`'s `configure`. |
| `GuildService` (`ban`, `kick`, `addRole`, `removeRole`, `member`, `members`, timeouts), `DiscordRole`, `highestColoredRole` | Removed; use JDA. |
| `DiscordGateway.registerCommands(specs, guilds)` | `DiscordBot.registerCommands(commands, guildId)`. |
| `DiscordGateway.route(router)`, `InteractionRouter` (`register`, `onComponent`, `onModal`) | `DiscordBot.onCommand(name)`, `onContextMenu(name)`, `onButton(prefix)`, `onSelect(prefix)`, `onModal(prefix)`, each returning a `SculkHandle`. |
| `DiscordGateway.awaitComponent(...)`, `closeAwaiting` | `DiscordBot.awaitButton(customId, timeout, filter)`, `awaitModal(...)`; cancelling the caller ends the wait. |
| `ComponentId` (`of`, `parse`, `part`) | Plain custom ids routed by prefix (`shop:buy`); `InteractionIds.unique(prefix)` for ids a collector waits on. |
| `ChannelId`, `GuildId`, `MessageId`, `RoleId`, `UserId`, `DiscordId` | `Snowflake`. |
| `isWellFormed` | `Snowflake.parseOrNull`. |
| `Mentions` (`None`, `All`, `Allow`, `user`, `role`) | `AllowedMentions` (`NONE`, `all`, `only`). |
| `discordCommand(name) { }`, `DiscordCommandBuilder` | `SlashCommand(name, description, options, ...)`; `ContextMenuCommand` for user and message menus. |
| `DiscordCommandSpec` | `DiscordCommandSpec`, the base of `SlashCommand` and `ContextMenuCommand`. |
| `CommandOption`, `OptionType` | `CommandOption` subclasses: `Text`, `Integer`, `Number`, `Bool`, `User`, `Channel`, `Role`, `Mentionable`, `Attachment`, `Subcommand`, `SubcommandGroup`. |
| `OptionChoice` | `Choice`. |
| `DiscordPermission` | `DiscordPermissions` (`ADMINISTRATOR`, `BAN_MEMBERS`, `KICK_MEMBERS`, `MANAGE_GUILD`, …), combined with `and`. |
| `DiscordCommandContext` (`option`, `optionOrNull`, `path`) | `CommandInteraction` (`text`, `integer`, `number`, `bool`, `entity`, `attachment`, `options`, `subcommands`). |
| `OptionValue` (`asString`, `asLong`, …) | `OptionValue` subclasses `Text`, `Integer`, `Number`, `Bool`, `Entity`, `Attachment`. |
| `Interaction` (`reply`, `defer`, `replyModal`) | `Interaction` (`reply`, `defer`, `editReply`, `followUp`); `openModal` on `CommandInteraction`, `ComponentInteraction` and `ContextMenuInteraction`. |
| `DeferredInteraction` (`respond`, `editOriginal`), `answer` | `Interaction.editReply`, `followUp`, `reply`. |
| `DiscordActor` (`holds`, `permissionsFor`, `roles`) | `Interaction.user` (`DiscordUser`), `member` (`DiscordMember`), `hasPermissions`, `requirePermissions`, `hasAnyRole`, `requireRoles`. |
| `ComponentInteraction` (`componentId`, `selected`) | `ComponentInteraction` (`customId`, `update`, `deferUpdate`); `ButtonInteraction`, and `SelectInteraction.values`. |
| `modal(id, title) { }`, `ModalBuilder`, `Modal` | `Modal(customId, title, components)` with `Label` around a `TextInput`, `StringSelect`, `RadioGroup` or `CheckboxGroup`. |
| `TextField`, `TextFieldStyle` | `TextInput`, `TextInputStyle` (`SHORT`, `PARAGRAPH`). |
| `ModalInteraction.field(name)` | `ModalSubmitInteraction.text(customId)`; `choice`, `choices`, `checked` for the other inputs. |
| `message { }`, `MessageBuilder`, `DiscordMessage` | `componentsMessage { }`, `ComponentsMessageBuilder`, giving a `ComponentsMessage`; `ClassicMessage` for content and embeds. Both are a `DiscordMessage`. |
| `Container`, `ContainerBuilder`, `Section`, `SectionBuilder`, `SectionAccessory`, `Thumbnail`, `MediaGallery`, `SelectOption`, `EntitySelect`, `RowBuilder`, `MessageComponent` | Same names in `studio.sculk.discord`. |
| `Text` | `TextDisplay`. |
| `Divider` | `Separator`. |
| `MediaItem`, `GalleryBuilder` | `GalleryItem(MediaItem(url))`, added with `gallery(...)`. |
| `Row` | `ActionRow`. |
| `Button`, `ButtonStyle` | `InteractiveButton` and `LinkButton` (both a `Button`); `ButtonStyle.PRIMARY`, `SECONDARY`, `SUCCESS`, `DANGER`. |
| `SelectMenu` | `StringSelect` (a `SelectMenu`). |
| `EntityKind` | `EntityKind.USER`, `ROLE`, `CHANNEL`, `MENTIONABLE`. |
| `rgbOf` | Removed; `container(accentColor = 0x1ABC9C)`. |
| `DiscordAttachment` (a received file) | Removed with message events; `DiscordAttachment` is now a file sent with a message (`attach(name, bytes)`). |
| `RateLimiter` | Removed; the backend and the webhook client wait out Discord's rate limits and fail with `DiscordFailure.RateLimited`. |
| `DiscordWebhook(url, ...)` | `DiscordWebhook.parse(url, settings)`, returning `SculkResult<DiscordWebhook>`, or `DiscordWebhook.of(id, token)`. |
| `DiscordWebhook.send(message, username, avatarUrl)` | `DiscordWebhook.send(message, WebhookOptions(username, avatarUrl))`; `edit` and `delete` added. |
| `DiscordWebhook.sendText(...)` | `DiscordWebhook.send(componentsMessage { text(...) })`. |

Behaviour:

- Every call is `suspend` and returns `SculkResult`, with a `DiscordFailure` (`Invalid`, `Rejected`, `RateLimited`,
  `NoSuchChannel`, `InteractionExpired`, `WebhookGone`, `Unreachable`, `Busy`).
- Messages, modals and commands are validated against Discord's limits (`DiscordLimits`) before they are sent;
  `validate()` returns every problem at once.
- Handlers run on an I/O thread with the scope's execution in their context, so `withGlobal`, `withRegion` and
  `withEntity` reach the world. A handler that throws is reported as `SculkFailure.OperationFailed`.
- Webhook sends are queued and bounded (`WebhookSettings.maxQueued`, `WebhookOverflow`).
- `text(template, "name" to value)` escapes values as Markdown; templates are trusted, values are not.

### Web

`sculk-web` and `sculk-web-ktor` keep their names; the package stays `studio.sculk.web` (`studio.sculk.web.ktor` for the engine).

| Sculk 5 | Sculk 6 |
| --- | --- |
| `SculkWeb.create(config, routes)` | `WebServer.open(scope, settings, routes, engine)`, suspending, returns `SculkResult<WebServer>` (`WebFailure.PortInUse`, `WebFailure.CannotBind`). |
| `SculkWeb.discover(...)`, `SculkWebProvider` | Removed; pass the engine explicitly: `KtorWebEngine()` from `sculk-web-ktor` (a `WebEngine`). |
| `SculkWeb.disabled(reason)` | Removed; don't open a server. |
| `SculkWebServer` | `WebServer` (`host`, `port`, `url`, `engine`, `addHealthCheck`, `close`). |
| `SculkWebServer.start()` | Removed; `WebServer.open` returns a server that is already listening. |
| `SculkWebServer.route(method, path) { }` | `Routes.build { get(path) { }; post(path) { }; put(...); delete(...) }`, or `route(Route)`, passed to `open`. |
| `SculkWebServer.static(prefix, resourceRoot)` | `Routes.Builder.files(prefix, FileRoot.of(directory))`. |
| `SculkWebServer.running` | `WebServer.isClosed`. |
| `WebConfig(port, bind, maxBodyBytes, trustedProxies)` | `WebSettings(port, host, ..., trustedProxies, limits = WebLimits(maxBodyBytes = ...))`. |
| `WebRequest.body` | `WebRequest.bodyText()`, or `body()` for bytes. |
| `WebRequest.query` (map) | `WebRequest.query(name)`, `queryAll(name)`. |
| `WebRequest.remoteAddress` | `WebRequest.clientAddress`. |
| `WebRequest.headers`, `header(name)` | `WebRequest.headers` (`WebHeaders`), `header(name)`. |
| `WebRequest.cookie(name)` | Removed; read the `Cookie` header with `header("Cookie")`. |
| `WebResponse.json(body)` | `WebResponse.json(body, status)`. |
| `WebResponse.error(status, message)` | `WebResponse.text(message, status)`, or `json(body, status)`. |
| `WebResponse.noContent()` | `WebResponse.status(204)`. |
| `WebResponse(status, body, contentType, headers)` | `WebResponse.text`, `json`, `bytes`, `file`; `withHeader(name, value)` adds a header. |
| `HttpMethod` | `HttpMethod`, with `HEAD` and `OPTIONS` added. |

Behaviour:

- A server belongs to the `SculkScope` it is opened in and stops when that scope closes.
- Routes are declared with typed path parameters (`PathParam.int("id")`, read with `request.param(...)`), per-route
  authentication (`WebAuth.bearer`, `WebAuth.hmacSha256`) and per-route rate limits (`RequestLimit`).
- `files` serves a directory on disk through `SafePath`, refusing `..` and absolute segments; 5's `static` served
  classpath resources.
- A handler that throws is answered 500 and reported to the scope's failure reporter.
- Tests use `FakeWebEngine` from `sculk-testkit`.

## Behaviour changes

| Area | Sculk 5 | Sculk 6 |
| --- | --- | --- |
| Command execution thread | Executors ran on the async dispatcher by default, without saying so. | Executors run in the context the spec declares; the default is the sender's ownership context. Async work is explicit. |
| Sidebar scoreboard | Replaced the player's scoreboard and could not restore it. | Presentation surfaces lease scoreboard state and restore it on close. |
| Folia | Declared in docs, never booted; HUD, holograms and nametags ran player work from the global task. | Every surface runs on the owning entity or region; tested on real Folia builds. Sidebar, below-name and nametag teams need `sculk-presentation-packets` and a packet backend on Folia, otherwise they report `Unavailable` (ADR-0023). |
| Packet guard | ProtocolLib handlers were unguarded. | Every backend runs handlers through the guard. |
| Integrations | Reflection resolved per call for Vault and LuckPerms. | Handles resolved once at startup. |
| Registry misses | Memoised forever. | Negative cache with expiry; providers can reload. |
| Directory watching | No debounce; one save reloaded several times. | Debounced, transactional reload. |
| Supported Minecraft | 1.21.x only. | 1.21.4 through 26.3, and 26.4 on Paper's alpha channel; see `COMPATIBILITY.md`. |
| Java | 21. | JVM 21 bytecode; Java 25 on 26.x servers. |
| Adventure | 4.x only. | 4.20 to 5.2 across the matrix. |

## Removed without replacement

| Symbol | Reason |
| --- | --- |
| `SculkBlocksKt` sculk-sensor helpers | Unused brand pun. |
| `PacketDebugService` | Undocumented and unused; PacketEvents' own tooling covers it. |
| `LegacyCodes` on the public surface | Legacy colour codes are not part of the 6 API; a one-shot migration utility converts stored templates. |

## Migrate

### Before you start

- **Gradle 9.7 or newer** on the 5.x project's wrapper, which the `studio.sculk` plugin requires
  (`./gradlew wrapper --gradle-version 9.7`). Gradle 9 runs on JDK 17 or newer.
- **Kotlin 2.4 or newer** for the plugin's own code; Sculk 6 is built with 2.5.0, which is recommended.
- **JDK 21** to build and run on Paper 1.21.x, **JDK 25** for Paper 26.x, Canvas and Velocity 4. Sculk's jars are
  JVM 21 bytecode either way (`COMPATIBILITY.md`).
- **Maven Central** in plugin resolution. The `studio.sculk` plugin is published there, not on the Gradle Plugin
  Portal, so `settings.gradle.kts` needs:

  ```kotlin
  pluginManagement {
      repositories {
          mavenCentral()
          gradlePluginPortal()
      }
  }
  ```

- **The plugin** in the 5.x project's `build.gradle.kts`, beside the plugins it already applies:

  ```kotlin
  plugins {
      id("studio.sculk") version "6.3.0"
  }
  ```

  A multi-project build applies it in each subproject that uses Sculk.

Commit or stash the project first, so the report and the rewrite are easy to review as a diff.

### Run it

With the plugin applied, run `./gradlew sculkMigrate`: a dry run that prints, and
writes to `build/reports/sculk/migrate.txt`, what it would change and what needs a person.
`./gradlew sculkMigrate --apply` writes the changes; a second run changes nothing. It works on the project it is
applied to, so run it in each subproject of a multi-project build. The table it uses is
`MigrationTable` in `sculk-tooling-core` (ADR-0051).

| Rewritten | Example |
| --- | --- |
| JitPack coordinates in `build.gradle(.kts)`, `settings.gradle(.kts)` and `gradle/libs.versions.toml` | `com.github.SculkStudios.sculk-library:sculk-platform:5.2.0` → `studio.sculk:sculk-paper:6.3.0` |
| Catalog versions named `sculk*` with a 5.x value | `sculk = "5.2.0"` → `sculk = "6.3.0"` |
| Imports of classes that moved package or were renamed | `studio.sculk.discord.webhook.DiscordWebhook` → `studio.sculk.discord.DiscordWebhook`; `studio.sculk.platform.SculkPlugin` → `studio.sculk.paper.SculkPaperPlugin`, and its uses in that file |
| Wildcard imports of folded packages | `studio.sculk.discord.message.*` → `studio.sculk.discord.*`, merged with any duplicate |

Reported with file and line, never rewritten: imports from a 5 package that has no 6 package (`gui`, `hud`,
`visual`, `series`, `scheduler`, `coroutine`, the rest of `platform`, `items` and `integrations`); the split
`sculk-integrations` artifact; `override fun setup()`, `SculkResult.failure(...)`, unary-plus registration,
`keep(...)`, the scheduler and coroutine scope, `sculk.events.listen`, `ItemBuilder`, `SculkMessages`,
`SculkTheme`, `MinecraftFont`, `LegacyCodes`; a JitPack repository. Behaviour changes (below) are never
detected; read them.

### Procedure

1. Run `./gradlew sculkMigrate` on the 5.x project for the report, then `sculkMigrate --apply`.
2. Replace module coordinates per the table above and import the 6 BOM.
3. Fix imports module by module, following the symbol tables.
4. Review every command executor and scheduled task for the execution context it needs.
5. Run against Paper 1.21.11 and 26.3 before release.
