package studio.sculk.region

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import java.util.Locale

/**
 * A typed setting a region can carry, such as whether players may fight in it or the text shown on
 * entering it. A plugin declares each of its flags once, as a top-level value, and uses that value
 * everywhere: flags are told apart by identity, so two declarations with the same name are two flags.
 *
 * ```kotlin
 * val PVP = RegionFlag.boolean("pvp")
 * val GREETING = RegionFlag.string("greeting")
 * ```
 *
 * In a configuration file a flag is written under its [name], with the value [read] accepts and
 * [write] produces: a section value, that is text, a number, a boolean or a list of them.
 */
@SculkExperimental
public class RegionFlag<T : Any> private constructor(
    /** The key in configuration files: lower-case letters, digits and `-`. */
    public val name: String,
    /** What [read] accepts, for error messages, such as "true or false". */
    public val expected: String,
    private val reader: (Any) -> T?,
    private val writer: (T) -> Any,
) {
    init {
        require(NAME.matches(name)) { "A flag name is 1 to 64 lower-case letters, digits and -, but was '$name'." }
    }

    /** [value] from a configuration section as this flag's type, or an [SculkFailure.InvalidInput] naming [expected]. */
    public fun read(value: Any?): SculkResult<T> {
        val read = value?.let { runCatching { reader(it) }.getOrNull() }
        return read?.let { SculkResult.success(it) }
            ?: SculkFailure.InvalidInput("flag $name", expected, value?.toString() ?: "nothing")
    }

    /** [value] as a configuration section value that [read] turns back into an equal one. */
    public fun write(value: T): Any = writer(value)

    override fun toString(): String = "RegionFlag($name)"

    @SculkExperimental
    public companion object {
        private val NAME = Regex("[a-z0-9][a-z0-9-]{0,63}")

        /** A flag that is on or off; reads `true`, `false`, `yes`, `no`, `on` and `off`. */
        public fun boolean(name: String): RegionFlag<Boolean> = RegionFlag(name, "true or false", { value ->
            when (value) {
                is Boolean -> value

                is String -> when (value.lowercase(Locale.ROOT)) {
                    "true", "yes", "on" -> true
                    "false", "no", "off" -> false
                    else -> null
                }

                else -> null
            }
        }, { it })

        /** A whole number in [range]. */
        public fun int(name: String, range: IntRange = Int.MIN_VALUE..Int.MAX_VALUE): RegionFlag<Int> =
            RegionFlag(name, "a whole number from ${range.first} to ${range.last}", { value ->
                val number = when (value) {
                    is Long -> value
                    is Int -> value.toLong()
                    is String -> value.trim().toLongOrNull()
                    else -> null
                }
                number?.takeIf { it in range.first..range.last }?.toInt()
            }, { it.toLong() })

        /** A decimal number in [range]; whole numbers read too. */
        public fun double(name: String, range: ClosedFloatingPointRange<Double> = -Double.MAX_VALUE..Double.MAX_VALUE): RegionFlag<Double> =
            RegionFlag(name, "a number from ${range.start} to ${range.endInclusive}", { value ->
                val number = when (value) {
                    is Number -> value.toDouble()
                    is String -> value.trim().toDoubleOrNull()
                    else -> null
                }
                number?.takeIf { it.isFinite() && it in range }
            }, { it })

        /**
         * Text, such as a MiniMessage template shown on entering. A template from a configuration file
         * is trusted as any template is: render values into it as placeholders, never by replacing text.
         */
        public fun string(name: String): RegionFlag<String> = RegionFlag(name, "text", { value ->
            when (value) {
                is String -> value
                is Number, is Boolean -> value.toString()
                else -> null
            }
        }, { it })

        /** A list of text, such as commands blocked inside. */
        public fun strings(name: String): RegionFlag<List<String>> = RegionFlag(name, "a list of text", { value ->
            (value as? List<*>)?.takeIf { list -> list.all { it is String || it is Number || it is Boolean } }?.map { it.toString() }
        }, { it })

        /** One constant of [type], written as its name in lower case; reads any case, with `-` for `_`. */
        public fun <E : Enum<E>> enum(name: String, type: Class<E>): RegionFlag<E> {
            val constants = type.enumConstants.associateBy { it.name.lowercase(Locale.ROOT) }
            return RegionFlag(name, "one of ${constants.keys.joinToString()}", { value ->
                (value as? String)?.let { constants[it.trim().lowercase(Locale.ROOT).replace('-', '_')] }
            }, { it.name.lowercase(Locale.ROOT) })
        }

        /** [enum] for a reified [E]. */
        public inline fun <reified E : Enum<E>> enum(name: String): RegionFlag<E> = enum(name, E::class.java)

        /**
         * A flag of the plugin's own type: [read] turns a section value (text, a number, a boolean, a
         * list or a nested map) into one, returning null for a value it refuses, and [write] turns one
         * back into a value [read] accepts. [expected] says what [read] accepts.
         */
        public fun <T : Any> of(name: String, expected: String, read: (Any) -> T?, write: (T) -> Any): RegionFlag<T> =
            RegionFlag(name, expected, read, write)
    }
}

/**
 * The flags a region carries, each with its value. Immutable: [with] and [without] return a copy.
 * No two flags of one set share a name, since a configuration file could not tell them apart.
 */
@SculkExperimental
public class RegionFlags private constructor(private val values: Map<RegionFlag<*>, Any>) {
    /** The flags set, in the order they were set. */
    public val flags: Set<RegionFlag<*>> get() = values.keys

    /** How many flags are set. */
    public val size: Int get() = values.size

    /** Whether no flag is set. */
    public fun isEmpty(): Boolean = values.isEmpty()

    /** The value of [flag], or null when it is not set. */
    public operator fun <T : Any> get(flag: RegionFlag<T>): T? {
        // with() stores a T under a RegionFlag<T> only.
        @Suppress("UNCHECKED_CAST")
        return values[flag] as T?
    }

    /** Whether [flag] is set. */
    public operator fun contains(flag: RegionFlag<*>): Boolean = flag in values

    /** These flags with [flag] set to [value]. Throws [IllegalArgumentException] when another flag here has its name. */
    public fun <T : Any> with(flag: RegionFlag<T>, value: T): RegionFlags {
        require(values.keys.none { it !== flag && it.name == flag.name }) { "Another flag named '${flag.name}' is already set." }
        return RegionFlags(LinkedHashMap(values).apply { put(flag, value) })
    }

    /** These flags without [flag]. */
    public fun without(flag: RegionFlag<*>): RegionFlags =
        if (flag !in values) this else RegionFlags(LinkedHashMap(values).apply { remove(flag) })

    /** The flags as a configuration section, each under its name. */
    public fun toSection(): Map<String, Any> =
        values.entries.associateTo(LinkedHashMap()) { (flag, value) -> flag.name to write(flag, value) }

    override fun equals(other: Any?): Boolean = other is RegionFlags && other.values == values

    override fun hashCode(): Int = values.hashCode()

    override fun toString(): String = values.entries.joinToString(prefix = "{", postfix = "}") { (flag, value) -> "${flag.name}=$value" }

    /** Sets flags for [RegionFlags.build]. */
    @SculkExperimental
    public class Builder internal constructor() {
        private var flags = EMPTY

        /** Sets [flag] to [value]. */
        public fun <T : Any> set(flag: RegionFlag<T>, value: T) {
            flags = flags.with(flag, value)
        }

        internal fun build(): RegionFlags = flags
    }

    @SculkExperimental
    public companion object {
        /** No flags. */
        public val EMPTY: RegionFlags = RegionFlags(emptyMap())

        /** The flags [build] sets: `RegionFlags.build { set(PVP, false) }`. */
        public fun build(build: Builder.() -> Unit): RegionFlags = Builder().apply(build).build()

        /**
         * The flags in [section], each key the name of one of [known]. An [SculkFailure.InvalidInput]
         * for a key no known flag has, naming the known ones, or for a value its flag refuses.
         */
        public fun read(section: Map<String, Any?>, known: Collection<RegionFlag<*>>): SculkResult<RegionFlags> {
            val byName = known.associateBy { it.name }
            var flags = EMPTY
            for ((name, value) in section) {
                val flag = byName[name] ?: return SculkFailure.InvalidInput(
                    "flag '$name'",
                    if (byName.isEmpty()) "no flags: this plugin declares none" else "one of ${byName.keys.sorted().joinToString()}",
                    name,
                )
                flags = when (val read = flag.read(value)) {
                    is SculkResult.Success -> flags.put(flag, read.value)
                    is SculkFailure -> return read
                }
            }
            return SculkResult.success(flags)
        }

        // A flag's own read gave the value, so it has the flag's type.
        @Suppress("UNCHECKED_CAST")
        private fun RegionFlags.put(flag: RegionFlag<*>, value: Any): RegionFlags = with(flag as RegionFlag<Any>, value)

        @Suppress("UNCHECKED_CAST")
        private fun write(flag: RegionFlag<*>, value: Any): Any = (flag as RegionFlag<Any>).write(value)
    }
}
