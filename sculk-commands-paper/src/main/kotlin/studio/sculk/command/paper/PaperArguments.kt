package studio.sculk.command.paper

import com.destroystokyo.paper.profile.PlayerProfile
import com.google.common.collect.Range
import com.mojang.brigadier.StringReader
import com.mojang.brigadier.exceptions.CommandSyntaxException
import io.papermc.paper.command.brigadier.CommandSourceStack
import io.papermc.paper.command.brigadier.argument.ArgumentTypes
import io.papermc.paper.command.brigadier.argument.predicate.ItemStackPredicate
import io.papermc.paper.entity.LookAnchor
import io.papermc.paper.math.BlockPosition
import io.papermc.paper.math.FinePosition
import io.papermc.paper.math.Rotation
import io.papermc.paper.registry.RegistryKey
import io.papermc.paper.registry.TypedKey
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TranslatableComponent
import net.kyori.adventure.text.TranslationArgument
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.Style
import org.bukkit.GameMode
import org.bukkit.HeightMap
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.block.BlockState
import org.bukkit.block.structure.Mirror
import org.bukkit.block.structure.StructureRotation
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import org.bukkit.scoreboard.Criteria
import org.bukkit.scoreboard.DisplaySlot
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.command.ArgumentRef
import studio.sculk.command.ArgumentShape
import studio.sculk.command.ArgumentType
import studio.sculk.command.CommandBuilder
import studio.sculk.command.CommandSource
import studio.sculk.command.NativeArgument
import com.mojang.brigadier.arguments.ArgumentType as BrigadierType

/**
 * An argument read by one of Paper's native argument types: the client parses, validates and
 * suggests it, and [resolve] turns the parsed value into what the executor reads, on the thread
 * the command runs on. Selectors such as `@p` resolve against the sender there.
 *
 * Outside a server, [parse] cannot run: these types need the game's registries and players.
 */
@SculkStable
public class PaperArgument<T : Any, N : Any> internal constructor(
    internal val native: BrigadierType<N>,
    override val expected: String,
    override val shape: ArgumentShape,
    private val resolve: (N, CommandSourceStack) -> T,
    // Resolving written text other than a selector may wait on the network, so it runs on Async.
    internal val blocksUnlessSelector: Boolean = false,
) : ArgumentType<T>,
    NativeArgument {
    internal fun resolveRaw(raw: Any, stack: CommandSourceStack): T {
        // Brigadier hands back the value this argument's native type parsed.
        @Suppress("UNCHECKED_CAST")
        return resolve(raw as N, stack)
    }

    override fun parse(text: String, source: CommandSource): SculkResult<T> {
        val stack = source.platformSender as? CommandSourceStack
            ?: return SculkFailure.InvalidInput("argument", "$expected, read by a Paper server", "'$text'")
        return try {
            val reader = StringReader(text)
            val parsed = native.parse(reader, stack)
            if (reader.canRead()) {
                SculkFailure.InvalidInput(
                    "argument",
                    expected,
                    "'$text'",
                )
            } else {
                SculkResult.success(resolve(parsed, stack))
            }
        } catch (invalid: CommandSyntaxException) {
            SculkFailure.InvalidInput("argument", expected, "'$text'", invalid.rawMessage.string)
        }
    }
}

internal fun <T : Any, N : Any> paper(
    native: BrigadierType<N>,
    expected: String,
    shape: ArgumentShape = ArgumentShape.WORD,
    blocksUnlessSelector: Boolean = false,
    resolve: (N, CommandSourceStack) -> T,
) = PaperArgument(native, expected, shape, resolve, blocksUnlessSelector)

/** One online player, by name or a single-player selector such as `@p`. */
@SculkStable
public fun CommandBuilder.onlinePlayer(name: String): ArgumentRef<Player> =
    argument(name, paper(ArgumentTypes.player(), "an online player") { resolver, stack -> resolver.resolve(stack).first() })

/** Any number of online players, by name or selector such as `@a`. */
@SculkStable
public fun CommandBuilder.onlinePlayers(name: String): ArgumentRef<List<Player>> =
    argument(name, paper(ArgumentTypes.players(), "online players") { resolver, stack -> resolver.resolve(stack) })

/**
 * Players by name, online or not, or by selector; resolves to their profiles. A name the server has
 * not cached is looked up with Mojang, so written names resolve on Async before the executor starts
 * on the sender's thread; a selector resolves on the sender's thread.
 */
@SculkStable
public fun CommandBuilder.playerProfiles(name: String): ArgumentRef<Collection<PlayerProfile>> = argument(
    name,
    paper(ArgumentTypes.playerProfiles(), "player names", blocksUnlessSelector = true) { resolver, stack ->
        resolver.resolve(stack)
    },
)

/** One entity, by UUID or a single-entity selector. */
@SculkStable
public fun CommandBuilder.entity(name: String): ArgumentRef<Entity> =
    argument(name, paper(ArgumentTypes.entity(), "an entity") { resolver, stack -> resolver.resolve(stack).first() })

/** One or more entities by selector, name or UUID; the list is never empty. */
@SculkStable
public fun CommandBuilder.entities(name: String): ArgumentRef<List<Entity>> =
    argument(name, paper(ArgumentTypes.entities(), "entities") { resolver, stack -> resolver.resolve(stack) })

/** Block coordinates, absolute or relative to the sender (`~ ~1 ~`). */
@SculkStable
public fun CommandBuilder.blockPosition(name: String): ArgumentRef<BlockPosition> =
    argument(name, paper(ArgumentTypes.blockPosition(), "block coordinates") { resolver, stack -> resolver.resolve(stack) })

/**
 * Exact coordinates, absolute or relative to the sender. With [centerIntegers], a whole number such as `5` reads as the
 * middle of its block, `5.5`, as `/summon` reads it.
 */
@SculkStable
public fun CommandBuilder.position(name: String, centerIntegers: Boolean = false): ArgumentRef<FinePosition> =
    argument(name, paper(ArgumentTypes.finePosition(centerIntegers), "coordinates") { resolver, stack -> resolver.resolve(stack) })

/** A yaw and pitch, absolute or relative to the sender (`~ ~10`), as `/tp` reads a facing. */
@SculkStable
public fun CommandBuilder.rotation(name: String): ArgumentRef<Rotation> =
    argument(name, paper(ArgumentTypes.rotation(), "a rotation such as 90 0") { resolver, stack -> resolver.resolve(stack) })

/** Which part of an entity to face from, `eyes` or `feet`, as `/tp facing` reads it. */
@SculkStable
public fun CommandBuilder.entityAnchor(name: String): ArgumentRef<LookAnchor> =
    argument(name, paper(ArgumentTypes.entityAnchor(), "eyes or feet") { anchor, _ -> anchor })

/** A height map such as `world_surface`, as `/spreadplayers` reads it. */
@SculkStable
public fun CommandBuilder.heightMap(name: String): ArgumentRef<HeightMap> =
    argument(name, paper(ArgumentTypes.heightMap(), "a height map") { map, _ -> map })

/** A loaded world, by key. */
@SculkStable
public fun CommandBuilder.world(name: String): ArgumentRef<World> =
    argument(name, paper(ArgumentTypes.world(), "a world") { world, _ -> world })

/** A game mode, by its lower-case name. */
@SculkStable
public fun CommandBuilder.gameMode(name: String): ArgumentRef<GameMode> =
    argument(name, paper(ArgumentTypes.gameMode(), "a game mode") { mode, _ -> mode })

/**
 * A test for items, such as `#minecraft:logs` or `diamond_sword[damage=0]`, as `/clear` reads it; the executor tests
 * stacks with it.
 */
@SculkStable
public fun CommandBuilder.itemPredicate(name: String): ArgumentRef<ItemStackPredicate> =
    argument(name, paper(ArgumentTypes.itemPredicate(), "an item test") { predicate, _ -> predicate })

/** An item with optional components, as `/give` reads it. */
@SculkStable
public fun CommandBuilder.itemStack(name: String): ArgumentRef<ItemStack> =
    argument(name, paper(ArgumentTypes.itemStack(), "an item") { item, _ -> item })

/** A block with optional state, as `/setblock` reads it. */
@SculkStable
public fun CommandBuilder.blockState(name: String): ArgumentRef<BlockState> =
    argument(name, paper(ArgumentTypes.blockState(), "a block") { state, _ -> state })

/** One of the sixteen named text colours, such as `gold`. */
@SculkStable
public fun CommandBuilder.namedColor(name: String): ArgumentRef<NamedTextColor> =
    argument(name, paper(ArgumentTypes.namedColor(), "a colour name") { colour, _ -> colour })

/** A text style written as JSON, such as `{"color":"gold","bold":true}`, with its click, hover and insertion removed. */
@SculkStable
public fun CommandBuilder.style(name: String): ArgumentRef<Style> = argument(
    name,
    paper(ArgumentTypes.style(), "a JSON text style", ArgumentShape.GREEDY) { style, _ ->
        style.clickEvent(null).hoverEvent(null).insertion(null)
    },
)

/** A scoreboard display slot such as `sidebar` or `sidebar.team.red`. */
@SculkStable
public fun CommandBuilder.displaySlot(name: String): ArgumentRef<DisplaySlot> =
    argument(name, paper(ArgumentTypes.scoreboardDisplaySlot(), "a display slot") { slot, _ -> slot })

/** A scoreboard objective criterion such as `dummy` or `minecraft.mined:minecraft.stone`. */
@SculkStable
public fun CommandBuilder.objectiveCriteria(name: String): ArgumentRef<Criteria> =
    argument(name, paper(ArgumentTypes.objectiveCriteria(), "an objective criterion") { criteria, _ -> criteria })

/** A namespaced key as Bukkit's [NamespacedKey]; a bare value takes the `minecraft` namespace. */
@SculkStable
public fun CommandBuilder.namespacedKey(name: String): ArgumentRef<NamespacedKey> =
    argument(name, paper(ArgumentTypes.namespacedKey(), "a key such as minecraft:stone") { key, _ -> key })

/** A range of whole numbers, `5`, `1..10`, `..3` or `7..`, as the `level` selector option reads it. */
@SculkStable
public fun CommandBuilder.intRange(name: String): ArgumentRef<NumberRange<Int>> = argument(
    name,
    paper(ArgumentTypes.integerRange(), "a range such as 1..10") { provider, _ -> NumberRange.of(provider.range()) },
)

/** A range of numbers, `0.5`, `1..2.5`, `..3` or `7..`, as the `distance` selector option reads it. */
@SculkStable
public fun CommandBuilder.doubleRange(name: String): ArgumentRef<NumberRange<Double>> = argument(
    name,
    paper(ArgumentTypes.doubleRange(), "a range such as 1..2.5") { provider, _ -> NumberRange.of(provider.range()) },
)

/** How a structure template is mirrored, as `/place template` reads it. */
@SculkStable
public fun CommandBuilder.templateMirror(name: String): ArgumentRef<Mirror> =
    argument(name, paper(ArgumentTypes.templateMirror(), "a mirror") { mirror, _ -> mirror })

/** How a structure template is rotated, as `/place template` reads it. */
@SculkStable
public fun CommandBuilder.templateRotation(name: String): ArgumentRef<StructureRotation> =
    argument(name, paper(ArgumentTypes.templateRotation(), "a rotation") { rotation, _ -> rotation })

/**
 * A text component written as JSON, as `/tellraw` reads it, with every click, hover and insertion
 * removed: anyone who may run the command could otherwise hand other players a link that runs a
 * command as them when clicked. Use [interactiveTextComponent] only for staff-only commands.
 */
@SculkStable
public fun CommandBuilder.textComponent(name: String): ArgumentRef<Component> = argument(
    name,
    paper(ArgumentTypes.component(), "a JSON text component", ArgumentShape.GREEDY) { component, _ ->
        component.withoutInteraction()
    },
)

/**
 * A text component written as JSON, kept as written, click and hover events included. A click event
 * runs a command as whoever clicks it, so only senders trusted with every command they could make
 * others run may use this argument; give its command a permission that says so.
 */
@SculkExperimental
public fun CommandBuilder.interactiveTextComponent(name: String): ArgumentRef<Component> =
    argument(name, paper(ArgumentTypes.component(), "a JSON text component", ArgumentShape.GREEDY) { component, _ -> component })

/** This component and everything inside it without click events, hover events or insertions. */
internal fun Component.withoutInteraction(): Component {
    val plain = style(style().clickEvent(null).hoverEvent(null).insertion(null)).children(children().map { it.withoutInteraction() })
    return if (plain is TranslatableComponent) {
        plain.arguments(
            plain.arguments().map { argument ->
                val value = argument.value()
                if (value is Component) TranslationArgument.component(value.withoutInteraction()) else argument
            },
        )
    } else {
        plain
    }
}

/** A game duration in ticks of at least [min], written as `20`, `5s` or `1d`. */
@SculkStable
public fun CommandBuilder.ticks(name: String, min: Int = 0): ArgumentRef<Int> =
    argument(name, paper(ArgumentTypes.time(min), "a time such as 20t, 5s or 1d") { ticks, _ -> ticks })

/** An entry of a registry, such as an enchantment or a biome, by key. */
@SculkStable
public fun <T : Any> CommandBuilder.registryEntry(name: String, registry: RegistryKey<T>): ArgumentRef<T> =
    argument(name, paper(ArgumentTypes.resource(registry), "a ${registry.key().value().replace('_', ' ')}") { entry, _ -> entry })

/**
 * A key of [registry], suggested from its entries but not required to name one, for commands that refer to entries a
 * data pack may add later; read the entry itself with [registryEntry].
 */
@SculkStable
public fun <T : Any> CommandBuilder.registryKey(name: String, registry: RegistryKey<T>): ArgumentRef<TypedKey<T>> =
    argument(name, paper(ArgumentTypes.resourceKey(registry), "a ${registry.key().value().replace('_', ' ')} key") { key, _ -> key })

/**
 * A range of numbers read from a command, either end open: `1..10` has both, `..3` only [max], `7..` only [min], and
 * `5` both equal.
 */
@SculkStable
public class NumberRange<T : Comparable<T>> internal constructor(public val min: T?, public val max: T?) {
    /** True when [value] lies within the range, ends included. */
    public fun includes(value: T): Boolean = (min == null || value >= min) && (max == null || value <= max)

    override fun equals(other: Any?): Boolean = other is NumberRange<*> && other.min == min && other.max == max

    override fun hashCode(): Int = 31 * (min?.hashCode() ?: 0) + (max?.hashCode() ?: 0)

    override fun toString(): String = if (min != null && min == max) "$min" else "${min ?: ""}..${max ?: ""}"

    internal companion object {
        fun <T : Comparable<T>> of(range: Range<T>): NumberRange<T> = NumberRange(
            if (range.hasLowerBound()) range.lowerEndpoint() else null,
            if (range.hasUpperBound()) range.upperEndpoint() else null,
        )
    }
}
