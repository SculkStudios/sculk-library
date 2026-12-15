package studio.sculk.config

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.modules.EmptySerializersModule
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.overwriteWith
import org.snakeyaml.engine.v2.nodes.MappingNode
import org.snakeyaml.engine.v2.nodes.ScalarNode
import org.snakeyaml.engine.v2.nodes.SequenceNode
import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import java.util.concurrent.ConcurrentHashMap

/** How a configuration file is read, upgraded and checked. */
@SculkStable
public class ConfigOptions<T : Any> internal constructor(private val file: String) {
    /**
     * The schema version this plugin writes. Raise it whenever the file changes shape; a [migration]
     * is needed only for a version whose keys move or change meaning, since new keys are added anyway.
     */
    public var version: Int = 1

    /**
     * The version of a file without a `config-version` key. 1 by default, so such a file runs every
     * migration; a file this plugin generated always has the key. Set it to 0 when files from before the
     * plugin used Sculk lack the key, and upgrade them with `migration(from = 0)`. Between 0 and [version].
     */
    @SculkExperimental
    public var assumeVersion: Int = 1

    /** Lines written at the top of a newly generated file. */
    public var header: List<String> = emptyList()

    /**
     * How `${NAME}` and `${NAME:-default}` placeholders in values and map keys are resolved; the
     * process environment by default. `$${NAME}` is the literal text `${NAME}`, and text saved from
     * code is escaped that way, so it reads back exactly as it was saved.
     */
    public var environment: (String) -> String? = System::getenv

    /**
     * Where the default [onUnknownKey] writes its warnings: the platform log through `System.Logger` by
     * default. Set it to the plugin's logger, `warn = logger::warning`, to have them under its name.
     */
    public var warn: (message: String) -> Unit = { message -> LOG.log(System.Logger.Level.WARNING, message) }

    // Keys already warned about, so a reload does not repeat a warning the operator has seen.
    private val warned: MutableSet<String> = ConcurrentHashMap.newKeySet()

    // The default handler, told apart by identity so the loader can give it the nearest known key.
    private val warnByDefault: (path: String, line: Int?) -> Unit = { path, line -> warnOnce(UnknownKey(path, line, null)) }

    /**
     * Called for each key the file has and the type does not read, such as a typo like `max-playres`,
     * after every successful load or reload. The key stays in the file. By default each key is
     * reported once, with its line and the key it most likely meant, through [warn]; replace this to
     * handle it otherwise, or with `{ _, _ -> }` to ignore unknown keys. Not called when [strict].
     */
    public var onUnknownKey: (path: String, line: Int?) -> Unit = warnByDefault

    /**
     * Fails a load or reload on the first unknown key, as an [InvalidConfig] naming the key, its line and
     * the key it most likely meant, instead of reading the rest and warning. Off by default, since a key
     * a newer version of the plugin dropped is otherwise harmless.
     */
    public var strict: Boolean = false

    /**
     * Creates a missing file readable and writable by its owner alone, where the file system has POSIX
     * permissions, for a file that holds credentials as plain `String`s not marked [SecretValue]. A type that holds
     * a [ConfigSecret] or a [SecretValue] property anywhere gets this without asking. An existing file always keeps
     * the permissions it has.
     */
    @SculkExperimental
    public var ownerOnly: Boolean = false

    internal fun unknownKey(key: UnknownKey) {
        if (onUnknownKey === warnByDefault) warnOnce(key) else onUnknownKey(key.path, key.line)
    }

    private fun warnOnce(key: UnknownKey) {
        if (!warned.add(key.path)) return
        val at = key.line?.let { " (line $it)" }.orEmpty()
        val advice = key.nearest?.let { "did you mean '$it'?" } ?: "check its spelling or remove it."
        warn("$file: unknown key '${key.path}'$at is kept but not read; $advice")
    }

    /**
     * Contextual serializers for this file's own types, beside [ConfigSerializers.DEFAULT]; one for a
     * class the defaults also cover replaces the default. A property uses one when it is marked
     * `@Contextual`: `serializers = SerializersModule { contextual(Money::class, MoneySerializer) }`.
     */
    public var serializers: SerializersModule = EmptySerializersModule()

    internal val module: SerializersModule get() = ConfigSerializers.DEFAULT overwriteWith serializers

    internal val migrations = sortedMapOf<Int, MigrationBuilder>()

    private companion object {
        val LOG: System.Logger = System.getLogger("studio.sculk.config")
    }
    internal val validations = mutableListOf<Violations.(T) -> Unit>()

    /**
     * Upgrades a file at version [from] to `from + 1`. Migrations run in order on the file's own
     * tree before it is decoded, and the original file is backed up first. A migration from 0 runs
     * only for a file that [assumeVersion] puts there.
     */
    public fun migration(from: Int, steps: MigrationBuilder.() -> Unit) {
        require(from >= 0) { "Config versions start at 0, the version assumeVersion can give a file without one." }
        check(from !in migrations) { "There is already a migration from version $from." }
        migrations[from] = MigrationBuilder().apply(steps)
    }

    /**
     * Adds checks that run after decoding, on every load, reload and save; every violation reported
     * through [Violations.ensure] fails it, and so does an [IllegalArgumentException] from `require`,
     * whose message is reported as the problem.
     */
    public fun validate(rule: Violations.(T) -> Unit) {
        validations += rule
    }
}

/** Edits applied to the file's tree when upgrading. Paths are dotted file keys, such as `storage.mysql.port`. */
@SculkStable
public class MigrationBuilder internal constructor() {
    // Each step answers what it changed, or null when it changed nothing, for ConfigPlan.
    @OptIn(SculkExperimental::class)
    internal val steps = mutableListOf<(root: MappingNode, from: Int) -> ConfigChange?>()

    /**
     * Moves a key, keeping its value and comments; into a section too, creating it, as in
     * `rename("motd", "messages.motd")`. Does nothing if [from] is absent.
     */
    @OptIn(SculkExperimental::class)
    public fun rename(from: String, to: String) {
        steps += { root, version -> if (YamlTree.move(root, from, to)) ConfigChange.Renamed(from, to, version) else null }
    }

    /** Removes the key at [path] with its value and comments. Does nothing if it is absent. */
    @OptIn(SculkExperimental::class)
    public fun remove(path: String) {
        steps += { root, version -> if (YamlTree.remove(root, path)) ConfigChange.Removed(path, version) else null }
    }

    /**
     * Replaces the value at [path] with what [change] returns for it, keeping the key's comments; the
     * value may change shape, so a list can become a section. [change] receives plain values, as
     * [ConfigSection] reads them: `String`, `Long`, `Double`, `Boolean`, null, `List` and
     * `Map<String, Any?>` in file order, text exactly as written with `${'$'}{NAME}` unresolved. It returns
     * the same kinds, any `Number`, `Collection` or `Map` with text keys, and its text is written as file
     * text, so a placeholder it keeps stays one. Entries of a section that remain keep their comments.
     * Does nothing if [path] is absent; an exception from [change] fails the load as an [InvalidConfig] at [path].
     *
     * [path] may reach many values: `*` stands for every key of a section or map, `[*]` for every item of a list,
     * `[2]` for one item, and `**` for any depth, so `menus.*.item` changes the item of every menu and
     * `rewards[*].command` the command of every reward. A key that is not letters, digits, `-` and `_` is quoted, as
     * in `sounds."block.note"`. Each value reached is changed on its own, a value before those inside it. Throws
     * [IllegalArgumentException] for a path that is not one.
     */
    @SculkExperimental
    public fun transform(path: String, change: (value: Any?) -> Any?) {
        require(path.isNotBlank()) { "A transform needs the dotted path of a key." }
        if (!ConfigPatterns.extended(path)) {
            steps += { root, version ->
                if (YamlTree.transform(root, path, version, change)) ConfigChange.Transformed(path, version) else null
            }
            return
        }
        val pattern = requireNotNull(ConfigPatterns.parse(path)) { "$path is not a path such as menus.*.item or rewards[*].command." }
        steps += { root, version ->
            val changed = ConfigPatterns.find(root, pattern).count { YamlTree.transform(it, version, change) }
            if (changed > 0) ConfigChange.Transformed(path, version) else null
        }
    }

    /**
     * Transforms the value of every key named [key], at any depth: in sections, maps and the items of lists, as
     * `transform("**.$key")` does, such as every `icon` of every menu and button. Keys the plugin no longer reads
     * are reached too.
     */
    @SculkExperimental
    public fun transformAll(key: String, change: (value: Any?) -> Any?) {
        require(key.isNotEmpty()) { "transformAll needs the name of a key." }
        transform("**." + ConfigPaths.quote(key), change)
    }

    /** Sets a scalar to [value] exactly as written, replacing what was there. */
    @OptIn(SculkExperimental::class)
    public fun set(path: String, value: String) {
        steps += { root, version ->
            YamlTree.set(root, path, YamlEncoding.scalar(value))
            ConfigChange.Set(path, value, version)
        }
    }

    /**
     * Sets the key at [path] to [value], creating the sections on the way: a number, a boolean, null, a list, or a
     * map with text keys, written as the file would write it, its text as file text. A `String` goes to the other
     * `set`, which writes it exactly as given. Throws [IllegalArgumentException] for a value of any other kind.
     */
    @SculkExperimental
    public fun set(path: String, value: Any?) {
        val written = Sections.write(value, text = { it })
        val shown = (written as? ScalarNode)?.value ?: if (written is SequenceNode) "a list" else "a section"
        steps += { root, version ->
            YamlTree.set(root, path, Sections.write(value, text = { it }))
            ConfigChange.Set(path, shown, version)
        }
    }
}

/** Collects validation problems; see [ConfigOptions.validate]. */
@SculkStable
public class Violations internal constructor() {
    internal class Problem(val path: String, val expected: String, val received: String)

    internal val problems = mutableListOf<Problem>()

    /**
     * Reports the key at [path] unless [condition] holds: `ensure(port != 25565, "port", "a port other than the server's") { port }`.
     * [received] is evaluated only when it does not.
     */
    public fun ensure(condition: Boolean, path: String, expected: String, received: () -> Any?) {
        if (!condition) problems += Problem(path, expected, received().toString())
    }

    /**
     * Reports the key at [path] unless [value] names a time zone, such as `Europe/Amsterdam`, `UTC` or `+02:00`, for a
     * zone kept as text: `zone("schedule.zone", schedule.zone)`.
     */
    @SculkExperimental
    public fun zone(path: String, value: String) {
        val known = try {
            ZoneIdSerializer.read(value.trim())
            true
        } catch (_: IllegalArgumentException) {
            false
        }
        ensure(known, path, "a time zone such as Europe/Amsterdam, UTC or +02:00") { value }
    }
}

/**
 * A [Secret] in a configuration file. Values typed this way are never echoed in errors:
 * `val password: ConfigSecret = Secret("")`. The default is written to a generated file, so it is a
 * placeholder such as an empty string, never a real credential.
 */
public typealias ConfigSecret =
    @Serializable(with = SecretSerializer::class)
    Secret

/** Reads and writes a [Secret] as plain text in the file and nowhere else. */
@SculkStable
public object SecretSerializer : KSerializer<Secret> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor(NodeDecoder.SECRET, PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Secret): Unit = encoder.encodeString(value.reveal())

    override fun deserialize(decoder: Decoder): Secret = Secret(decoder.decodeString())
}
