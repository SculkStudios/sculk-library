package studio.sculk.entity

import com.destroystokyo.paper.entity.ai.GoalType
import net.kyori.adventure.text.Component
import org.bukkit.NamespacedKey
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Mob
import org.bukkit.inventory.EquipmentSlot
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.ItemSpec
import studio.sculk.pdc.PdcKey
import studio.sculk.pdc.PdcValue
import studio.sculk.text.Text

/**
 * A trusted MiniMessage [template] and the [values] it reads as `<key>`. Values are inserted as
 * plain text and never parsed, so a player name with `<red>` in it is printed, not obeyed.
 */
@SculkExperimental
public class EntityName(public val template: String, values: Map<String, String> = emptyMap()) {
    public val values: Map<String, String> = values.toMap()

    init {
        require(template.isNotBlank()) { "an entity's name template must not be blank" }
        this.values.keys.forEach { key ->
            require(TAG_NAME.matches(key)) { "a value's key is a tag name of a-z, 0-9, '_' and '-', not '$key'" }
        }
    }

    /** The name as [text] renders it. */
    public fun render(text: Text): Component = text.render(template, values)

    override fun equals(other: Any?): Boolean = other is EntityName && other.template == template && other.values == values

    override fun hashCode(): Int = 31 * template.hashCode() + values.hashCode()

    override fun toString(): String = "EntityName($template, $values)"

    private companion object {
        val TAG_NAME = Regex("[a-z0-9_-]+")
    }
}

/** A [MobGoal] at the priority it is added with. */
@SculkExperimental
public class PrioritizedGoal internal constructor(public val priority: Int, public val goal: MobGoal<*>) {
    override fun equals(other: Any?): Boolean = other is PrioritizedGoal && other.priority == priority && other.goal === goal

    override fun hashCode(): Int = 31 * priority + System.identityHashCode(goal)

    override fun toString(): String = "$priority: $goal"
}

/**
 * Everything about an entity that does not depend on where it stands. Immutable and reusable: spawn
 * one spec as often as you like, or derive variants with [with]. Every property is applied before
 * the entity enters the world, so no player, plugin or tick ever sees it half-configured.
 *
 * ```kotlin
 * val guard = entity<Zombie> {
 *     name("<red>Guard <name>", "name" to "Ada")
 *     persistent = true
 *     attribute(AttributeKey.MAX_HEALTH, 40.0)
 *     equip(EquipmentSlot.HAND, item(Material.IRON_SWORD), dropChance = 0f)
 *     removeGoals(GoalType.MOVE)
 *     goal(1, guardPost)
 * }
 * ```
 *
 * Settings that only a living entity or a mob has are extensions that exist only for such a [T]:
 * [ai], [attribute], [equip] and [goal] do not compile on a spec for an entity that is not living.
 *
 * Building a spec touches no world, so any thread may; [Entities.spawn] states where spawning runs.
 */
@SculkExperimental
public class EntitySpec<T : Entity> internal constructor(builder: EntitySpecBuilder<T>) {
    /** The Bukkit interface of the entity, such as `Zombie::class.java`; Paper picks the entity type from it. */
    public val type: Class<T> = builder.type

    /** The name above the entity, or null for none. */
    public val name: EntityName? = builder.name

    /** Whether the name shows without looking straight at the entity. */
    public val nameVisible: Boolean = builder.nameVisible

    public val glowing: Boolean = builder.glowing
    public val gravity: Boolean = builder.gravity
    public val silent: Boolean = builder.silent
    public val invulnerable: Boolean = builder.invulnerable

    /**
     * Whether the entity is saved with its chunk. A persistent entity unloads and loads again with
     * its chunk, and stays in the world when its handle's scope closes; any other entity is gone when
     * its chunk unloads and is removed when that scope closes.
     */
    public val persistent: Boolean = builder.persistent

    /**
     * Whether Minecraft rolls what it rolls for a natural spawn before the spec applies: a baby
     * zombie, random armour, a chicken jockey, a random variant. Off, the entity is exactly the spec
     * and the type's defaults.
     */
    public val randomized: Boolean = builder.randomized

    /** For a living entity, whether it thinks and moves on its own; false freezes it in place. */
    public val ai: Boolean = builder.aiEnabled

    /** Base values of attributes, for a living entity. */
    public val attributes: Map<AttributeKey, Double> = builder.attributes.toMap()

    public val equipment: Map<EquipmentSlot, EquipmentItem> = builder.equipment.toMap()

    /** Persistent data written to the entity, which a persistent entity keeps across restarts. */
    public val data: List<PdcValue<*>> = builder.data.values.toList()

    /** Kinds of goal removed from a mob, Minecraft's own included, before [goals] are added. */
    public val removedGoals: Set<GoalType> = builder.removedGoals.toSet()

    /** Goals added to a mob, and added again whenever the mob loads into the world anew. */
    public val goals: List<PrioritizedGoal> = builder.goals.values.toList()

    /** A copy with [change] applied on top of this spec. */
    public fun with(change: EntitySpecBuilder<T>.() -> Unit): EntitySpec<T> = EntitySpecBuilder.from(this).apply(change).build()

    override fun toString(): String = "EntitySpec(${type.simpleName}, name=${name?.template}, persistent=$persistent)"
}

/** Marks the entity DSL so a nested block cannot reach an outer builder by accident. */
@SculkExperimental
@DslMarker
public annotation class EntityDsl

/** Builds an [EntitySpec]; see [entity]. */
@SculkExperimental
@EntityDsl
public class EntitySpecBuilder<T : Entity> internal constructor(internal val type: Class<T>) {
    internal var name: EntityName? = null
    internal var nameVisible: Boolean = false
    internal var aiEnabled: Boolean = true
    internal val attributes = LinkedHashMap<AttributeKey, Double>()
    internal val equipment = LinkedHashMap<EquipmentSlot, EquipmentItem>()
    internal val data = LinkedHashMap<PdcKey<*>, PdcValue<*>>()
    internal val removedGoals = LinkedHashSet<GoalType>()
    internal val goals = LinkedHashMap<Pair<Class<*>, NamespacedKey>, PrioritizedGoal>()

    public var glowing: Boolean = false
    public var gravity: Boolean = true
    public var silent: Boolean = false
    public var invulnerable: Boolean = false
    public var persistent: Boolean = false
    public var randomized: Boolean = false

    /** Shows [template] above the entity, with [values] as plain-text placeholders; [visible] false shows it only when looked at. */
    public fun name(template: String, vararg values: Pair<String, String>, visible: Boolean = true) {
        name = EntityName(template, values.toMap())
        nameVisible = visible
    }

    /** Writes [value] under [key]; writing the same key twice keeps the last value. */
    public fun <V : Any> data(key: PdcKey<V>, value: V) {
        data[key] = PdcValue(key, value)
    }

    internal fun build(): EntitySpec<T> = EntitySpec(this)

    internal companion object {
        fun <T : Entity> from(spec: EntitySpec<T>): EntitySpecBuilder<T> = EntitySpecBuilder(spec.type).apply {
            name = spec.name
            nameVisible = spec.nameVisible
            aiEnabled = spec.ai
            attributes.putAll(spec.attributes)
            equipment.putAll(spec.equipment)
            spec.data.forEach { data[it.key] = it }
            removedGoals.addAll(spec.removedGoals)
            spec.goals.forEach { goals[it.goal.type to it.goal.key] = it }
            glowing = spec.glowing
            gravity = spec.gravity
            silent = spec.silent
            invulnerable = spec.invulnerable
            persistent = spec.persistent
            randomized = spec.randomized
        }
    }
}

/** Whether a living entity thinks and moves on its own; see [EntitySpec.ai]. */
@SculkExperimental
public var <T : LivingEntity> EntitySpecBuilder<T>.ai: Boolean
    get() = aiEnabled
    set(value) {
        aiEnabled = value
    }

/** Sets [attribute]'s base value; setting `max_health` also spawns the entity at that health. */
@SculkExperimental
public fun <T : LivingEntity> EntitySpecBuilder<T>.attribute(attribute: AttributeKey, base: Double) {
    require(base.isFinite()) { "an attribute's base value must be finite, was $base" }
    attributes[attribute] = base
}

/** Puts [item] in [slot], never dropped by a mob nor taken off an armour stand. */
@SculkExperimental
public fun <T : LivingEntity> EntitySpecBuilder<T>.equip(slot: EquipmentSlot, item: ItemSpec) {
    equipment[slot] = EquipmentItem(item)
}

/** Puts [item] in [slot] of a mob, dropped on death with [dropChance]: 0 never, 1 always. */
@SculkExperimental
public fun <T : Mob> EntitySpecBuilder<T>.equip(slot: EquipmentSlot, item: ItemSpec, dropChance: Float) {
    equipment[slot] = EquipmentItem(item, dropChance)
}

/** Removes every goal of [types] from the mob, Minecraft's own included; see [removeGoals]. */
@SculkExperimental
public fun <T : Mob> EntitySpecBuilder<T>.removeGoals(vararg types: GoalType) {
    removedGoals += types
}

/** Adds [goal] at [priority], lower first; a goal with the same key replaces the earlier one. */
@SculkExperimental
public fun <T : Mob> EntitySpecBuilder<T>.goal(priority: Int, goal: MobGoal<in T>) {
    require(priority >= 0) { "a goal's priority is 0 or more, was $priority" }
    goals[goal.type to goal.key] = PrioritizedGoal(priority, goal)
}

/** Declares an entity of [type]; see [EntitySpec]. */
@SculkExperimental
public fun <T : Entity> entity(type: Class<T>, build: EntitySpecBuilder<T>.() -> Unit = {}): EntitySpec<T> =
    EntitySpecBuilder(type).apply(build).build()

/** Declares an entity of type [T]; see [EntitySpec]. */
@SculkExperimental
public inline fun <reified T : Entity> entity(noinline build: EntitySpecBuilder<T>.() -> Unit = {}): EntitySpec<T> =
    entity(T::class.java, build)
