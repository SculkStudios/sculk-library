package studio.sculk.config

import kotlinx.serialization.KSerializer
import org.snakeyaml.engine.v2.exceptions.MarkedYamlEngineException
import org.snakeyaml.engine.v2.exceptions.YamlEngineException
import org.snakeyaml.engine.v2.nodes.MappingNode
import org.snakeyaml.engine.v2.nodes.Node
import org.snakeyaml.engine.v2.nodes.NodeTuple
import org.snakeyaml.engine.v2.nodes.ScalarNode
import org.snakeyaml.engine.v2.nodes.Tag
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.flatMap
import studio.sculk.io.DurableFiles
import studio.sculk.map
import java.io.IOException
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import kotlin.io.path.name
import kotlin.io.path.readText

/** Reading, upgrading, validating and writing one file. Every path ends in a [SculkResult]. */
internal object ConfigLoader {
    class Loaded<T>(val value: T, val text: String, private val encoded: MappingNode) {
        // Callers may mutate the value before saving. Only a private copy of its original encoding may receive structural edits.
        fun baseline(): MappingNode = YamlTree.copy(encoded) as MappingNode
    }

    class Staged<T>(val loaded: Loaded<T>, val destination: ConfigCommit) {
        fun commit(): SculkResult<Loaded<T>> = ConfigCommit.commit(listOf(destination)).map { loaded }
    }

    fun <T : Any> read(path: Path, serializer: KSerializer<T>, options: ConfigOptions<T>): SculkResult<Loaded<T>> =
        stage(path, serializer, options).flatMap { it.commit() }

    /** What [read] would load, with its writes held back for [Staged.commit]. */
    fun <T : Any> stage(path: Path, serializer: KSerializer<T>, options: ConfigOptions<T>): SculkResult<Staged<T>> = guarded(path, "read") {
        val context = DecodeContext(path.name, options.environment, options.module)
        val staged = path.readIfPresent()?.let { upgrade(path, it, serializer, options, context) }
            ?: generate(path, serializer, options, context)
        context.unknownKeys.forEach(options::unknownKey)
        staged
    }

    /**
     * Merges [value] into the file and writes it only if the merged file loads back as valid, and only
     * if the file still holds [lastWritten]: anything else is an operator's edit, refused as a [ConfigConflict].
     * A missing file is written anew. [prepare] edits the file's tree before the merge.
     */
    fun <T : Any> save(
        path: Path,
        serializer: KSerializer<T>,
        options: ConfigOptions<T>,
        value: T,
        lastWritten: Loaded<T>,
        prepare: (MappingNode) -> Unit = {},
    ): SculkResult<Loaded<T>> {
        return guarded(path, "save") { path.readIfPresent() }.flatMap { original ->
            if (original != null && original != lastWritten.text) return@flatMap ConfigConflict(path.name)
            guarded(path, "save") {
                var shared: InvalidConfig? = null
                val tree = original?.let {
                    YamlTree.parse(it) { key, node ->
                        shared = InvalidConfig(
                            path.name,
                            key,
                            node.line(),
                            "independent sections for different values",
                            "a shared YAML anchor",
                            "Expand the alias before editing these settings separately.",
                        )
                    }.also(prepare)
                } ?: YamlTree.emptyMapping()
                // Replay structural changes on both trees so moved and copied entries keep their own typed baseline.
                val baseline = lastWritten.baseline().also(prepare)
                val requested = YamlEncoding.encode(serializer, value, options.module)
                val expected = shared?.let { YamlTree.print(requested) }
                YamlTree.merge(tree, requested, baseline, keys(options))
                setVersion(tree, options.version, first = original == null)
                val saved = decode(tree, serializer, options, DecodeContext(path.name, options.environment, options.module))
                val encoded = YamlEncoding.encode(serializer, saved, options.module) as MappingNode
                shared?.let { conflict ->
                    if (YamlTree.print(encoded) != expected) {
                        throw ConfigDecodingException(conflict)
                    }
                }
                val text = YamlTree.print(tree)
                if (!YamlTree.readable(text)) throw ConfigDecodingException(unwritable(path))
                Staged(Loaded(saved, text, encoded), ConfigCommit(path, original, text, ownerOnly(serializer, options)))
            }.flatMap { it.commit() }
        }
    }

    /** An edited value, and the structural edits a save applies to the file's tree before merging it. */
    class Edited<T>(val value: T, val replay: (MappingNode) -> Unit)

    /** [current] with [edits] applied in order, decoded and checked as a load would; nothing is written. */
    @OptIn(SculkExperimental::class)
    fun <T : Any> edit(
        path: Path,
        serializer: KSerializer<T>,
        options: ConfigOptions<T>,
        current: T,
        edits: List<ConfigEdit>,
    ): SculkResult<Edited<T>> = guarded(path, "edit") {
        val editing = editing(path, serializer, options, current)
        edits.forEach(editing::apply)
        Edited(decode(editing.tree, serializer, options, DecodeContext(path.name, options.environment, options.module)), editing::replay)
    }

    /**
     * The settings and collections of [loaded] with [edits] applied, with the placeholders a save would leave in the
     * file. The result is not checked: an edit that cannot be applied fails, a value a load would refuse does not.
     */
    @OptIn(SculkExperimental::class)
    fun <T : Any> preview(
        path: Path,
        serializer: KSerializer<T>,
        options: ConfigOptions<T>,
        loaded: Loaded<T>,
        edits: List<ConfigEdit>,
    ): SculkResult<ConfigLayout> = guarded(path, "edit") {
        val editing = editing(path, serializer, options, loaded.value)
        edits.forEach(editing::apply)
        layout(serializer, options, editing.tree, Written(loaded, options, editing).after(editing.tree), collect = true)
    }

    /** The file's own tree as a save after [editing] leaves it: a value the edits keep keeps its source text, placeholders included. */
    class Written(loaded: Loaded<*>, private val options: ConfigOptions<*>, editing: ConfigEditing) {
        private val file = YamlTree.parse(loaded.text).also(editing::replay)
        private val baseline = loaded.baseline().also(editing::replay)

        /** The file's tree once [tree] is merged into it as [save] merges. Each call edits and returns the same tree. */
        fun after(tree: MappingNode): Node = YamlTree.merge(file, YamlTree.copy(tree), baseline, keys(options))
    }

    /** The value at [at] of [current] with [edits] applied, read by [reader] without the annotations' checks. */
    @OptIn(SculkExperimental::class)
    fun <T : Any, E> get(
        path: Path,
        serializer: KSerializer<T>,
        options: ConfigOptions<T>,
        current: T,
        at: String,
        reader: KSerializer<E>,
        edits: List<ConfigEdit>,
    ): SculkResult<E> = guarded(path, "edit") {
        val editing = editing(path, serializer, options, current)
        edits.forEach(editing::apply)
        valueAt(path, serializer, options, editing.tree, at, reader)
    }

    /** The value at [at] of [tree], read by [reader] without the annotations' checks; throws [ConfigDecodingException]. */
    fun <E> valueAt(
        path: Path,
        serializer: KSerializer<*>,
        options: ConfigOptions<*>,
        tree: MappingNode,
        at: String,
        reader: KSerializer<E>,
    ): E {
        val steps = steps(at) ?: throw ConfigDecodingException(InvalidConfig(path.name, at, null, "a setting of this configuration", at))
        val slot = ConfigSchema.at(ConfigSchema.root(serializer.descriptor, options.module), steps, options.module)
        val wanted = ConfigSchema.slot(reader.descriptor, emptyList(), options.module)
        if (slot == null || !slot.sameType(wanted, options.module)) {
            val found = slot?.descriptor?.serialName?.removeSuffix("?") ?: "nothing"
            throw ConfigDecodingException(InvalidConfig(path.name, at, null, "a value of ${wanted.descriptor.serialName}", found))
        }
        val node = YamlTree.at(tree, steps, keys(options))
            ?: throw ConfigDecodingException(InvalidConfig(path.name, at, null, "a value at $at", "none"))
        val context = DecodeContext(path.name, options.environment, options.module, lenient = true)
        return ValueDecoder(context, node, at).decodeSerializableValue(reader)
    }

    /** What the type declares at [at], or null when it has nothing there; the top for an empty path. */
    fun slot(serializer: KSerializer<*>, options: ConfigOptions<*>, at: String): Slot? {
        val steps = steps(at) ?: return null
        return ConfigSchema.at(ConfigSchema.root(serializer.descriptor, options.module), steps, options.module)
    }

    private fun steps(path: String): List<Step>? = if (path.isEmpty()) emptyList() else ConfigPaths.parse(path)

    /** The settings, and with [collect] the collections, of [encoded], read against [raw], the file's tree, for placeholders. */
    fun <T : Any> layout(serializer: KSerializer<T>, options: ConfigOptions<T>, encoded: Node, raw: Node?, collect: Boolean): ConfigLayout =
        ConfigLayouts(options.module, keys(options), collect).of(ConfigSchema.root(serializer.descriptor, options.module), encoded, raw)

    // A map key reads the environment as a value does; the encoded tree escapes its keys, so they read as written.
    fun keys(options: ConfigOptions<*>): (String) -> String = { text -> Placeholders.resolveLeniently(text, options.environment) }

    fun <T : Any> editing(path: Path, serializer: KSerializer<T>, options: ConfigOptions<T>, current: T): ConfigEditing = ConfigEditing(
        path.name,
        ConfigSchema.root(serializer.descriptor, options.module),
        options.module,
        keys(options),
        YamlEncoding.encode(serializer, current, options.module) as MappingNode,
    ) { tree ->
        val context = DecodeContext(path.name, options.environment, options.module, lenient = true)
        val value = ValueDecoder(context, tree, "", ignoredKeys = setOf(SculkConfig.VERSION_KEY)).decodeSerializableValue(serializer)
        YamlEncoding.encode(serializer, value, options.module) as MappingNode
    }

    inline fun <T> guarded(path: Path, operation: String, block: () -> T): SculkResult<T> {
        val file = path.name
        return try {
            SculkResult.success(block())
        } catch (invalid: ConfigDecodingException) {
            val failure = invalid.failure
            InvalidConfig(file, failure.path, failure.line, failure.expected, failure.received, failure.hint, failure.source)
        } catch (syntax: MarkedYamlEngineException) {
            // The exception's message quotes the offending line, which may hold a secret; only the problem is kept.
            val line = syntax.problemMark.map { it.line + 1 }.orElse(null)
            InvalidConfig(
                file,
                "",
                line,
                "valid YAML",
                syntax.problem ?: "a syntax error",
                "Check indentation and quoting around that line.",
            )
        } catch (syntax: YamlEngineException) {
            InvalidConfig(file, "", null, "valid YAML", syntax.message ?: "a syntax error")
        } catch (io: IOException) {
            SculkFailure.OperationFailed("$operation $file", io)
        }
    }

    private fun <T : Any> generate(path: Path, serializer: KSerializer<T>, options: ConfigOptions<T>, context: DecodeContext): Staged<T> {
        val defaults = try {
            decode(YamlTree.emptyMapping(), serializer, options, context)
        } catch (invalid: ConfigDecodingException) {
            throw IllegalStateException(
                "${serializer.descriptor.serialName} needs a valid default for every property so ${path.name} can be generated: " +
                    invalid.failure.message,
                invalid,
            )
        }
        val tree = YamlEncoding.encode(serializer, defaults, options.module) as MappingNode
        setVersion(tree, options.version, first = true)
        tree.value.getOrNull(1)?.keyNode?.let { first -> first.blockComments = YamlEncoding.blankLine() + first.blockComments.orEmpty() }
        if (options.header.isNotEmpty()) {
            val version = tree.value.first().keyNode
            version.blockComments = YamlEncoding.comments(options.header) + YamlEncoding.blankLine() + version.blockComments.orEmpty()
        }
        val text = YamlTree.print(tree)
        return Staged(Loaded(defaults, text, tree), ConfigCommit(path, null, text, ownerOnly(serializer, options)))
    }

    private fun <T : Any> upgrade(
        path: Path,
        original: String,
        serializer: KSerializer<T>,
        options: ConfigOptions<T>,
        context: DecodeContext,
    ): Staged<T> {
        val upgraded = upgraded(path, original, serializer, options, context)
        val backup = if (upgraded.backsUp(options.version)) path.resolveSibling("${path.name}.v${upgraded.fileVersion}.bak") else null
        return Staged(upgraded.loaded, ConfigCommit(path, original, upgraded.loaded.text, backup = backup))
    }

    /** The plain values of [path], as [Sections] reads them with text as written; nothing is written. */
    fun values(path: Path): SculkResult<Map<String, Any?>> = guarded(path, "read") {
        val tree = YamlTree.parse(path.readText())
        val values = try {
            Sections.read(tree) { it }
        } catch (_: IllegalArgumentException) {
            throw ConfigDecodingException(
                InvalidConfig(path.name, "", null, "sections whose keys are text", "a key that is a list or a section"),
            )
        }
        (values as Map<*, *>).entries.associateTo(LinkedHashMap()) { (key, value) -> key as String to value }
    }

    /**
     * Writes [values] to [path] as [SculkConfig.write] describes. A value of a kind a section cannot hold throws
     * [IllegalArgumentException] before anything is written.
     */
    fun writeValues(path: Path, values: Map<String, Any?>, header: List<String>, fileText: Boolean, ownerOnly: Boolean): SculkResult<Unit> {
        val written: (String) -> String = if (fileText) { text -> text } else Placeholders::escape
        val tree = Sections.write(values, written, written) as MappingNode
        if (header.isNotEmpty()) {
            val first = tree.value.firstOrNull()?.keyNode ?: tree
            first.blockComments = YamlEncoding.comments(header) + YamlEncoding.blankLine() + first.blockComments.orEmpty()
        }
        return guarded(path, "write") {
            val text = YamlTree.print(tree)
            if (!YamlTree.readable(text)) throw ConfigDecodingException(unwritable(path))
            write(path, text, ownerOnly)
        }
    }

    /** What [read] would do to [path], worked out on its text without writing anything. */
    @OptIn(SculkExperimental::class)
    fun <T : Any> plan(path: Path, serializer: KSerializer<T>, options: ConfigOptions<T>): SculkResult<ConfigPlan> = guarded(path, "plan") {
        val original = try {
            path.readText()
        } catch (_: NoSuchFileException) {
            null
        }
        if (original == null) {
            ConfigPlan(path.name, null, options.version, emptyList(), emptyList(), rewrites = true)
        } else {
            val context = DecodeContext(path.name, options.environment, options.module)
            val upgraded = upgraded(path, original, serializer, options, context)
            val unknown = context.unknownKeys.map { it.path }
            ConfigPlan(
                path.name,
                upgraded.fileVersion,
                options.version,
                upgraded.changes,
                unknown,
                upgraded.rewrites,
                upgraded.versionAssumed,
                upgraded.reformats,
            )
        }
    }

    @OptIn(SculkExperimental::class)
    private class Upgraded<T>(
        val loaded: Loaded<T>,
        val fileVersion: Int,
        val changes: List<ConfigChange>,
        val rewrites: Boolean,
        val versionAssumed: Boolean,
        val reformats: Boolean,
    ) {
        /**
         * Whether the original is copied aside before the rewrite: when migrations run, and the first
         * time a file the plugin did not write is rewritten, since its own layout is lost then.
         */
        fun backsUp(version: Int): Boolean = rewrites && (fileVersion < version || versionAssumed || reformats)
    }

    /** [original] migrated, decoded, checked and completed with the keys it lacks; the file is not touched. */
    @OptIn(SculkExperimental::class)
    private fun <T : Any> upgraded(
        path: Path,
        original: String,
        serializer: KSerializer<T>,
        options: ConfigOptions<T>,
        context: DecodeContext,
    ): Upgraded<T> {
        val tree = YamlTree.parse(original)
        val versionNode = tree.value.firstOrNull { YamlTree.keyOf(it) == SculkConfig.VERSION_KEY }
        require(options.assumeVersion in 0..options.version) {
            "assumeVersion is ${options.assumeVersion}; it must be between 0 and the current version ${options.version}."
        }
        val fileVersion = if (versionNode == null) options.assumeVersion else (versionNode.valueNode as? ScalarNode)?.value?.toIntOrNull()
        if (fileVersion == null || fileVersion !in 0..options.version) {
            val newer = "This file was written by a newer version of the plugin.".takeIf {
                fileVersion != null && fileVersion > options.version
            }
            throw ConfigDecodingException(
                InvalidConfig(
                    path.name,
                    SculkConfig.VERSION_KEY,
                    versionNode?.keyNode?.line(),
                    "an integer between 0 and ${options.version}",
                    fileVersion?.toString() ?: "an invalid version",
                    newer,
                ),
            )
        }
        val changes = mutableListOf<ConfigChange>()
        for (from in fileVersion until options.version) {
            options.migrations[from]?.steps?.forEach { step -> step(tree, from)?.let(changes::add) }
        }
        mergeDefaults(path, tree, serializer, options) { key, node -> changes += ConfigChange.Added(key, (node as? ScalarNode)?.value) }
        val value = decode(tree, serializer, options, context)
        if (options.strict) {
            context.unknownKeys.minByOrNull { it.line ?: Int.MAX_VALUE }?.let { throw ConfigDecodingException(unknown(path, it)) }
        }
        val encoded = YamlEncoding.encode(serializer, value, options.module) as MappingNode
        YamlTree.fillMissing(tree, encoded) { key, node ->
            changes += ConfigChange.Added(key, (node as? ScalarNode)?.value)
        }
        if (versionNode == null) changes += ConfigChange.Added(SculkConfig.VERSION_KEY, options.version.toString())
        setVersion(tree, options.version, first = false)
        val text = YamlTree.print(tree)
        // A file the writer cannot write back readably is left as the operator wrote it; it still loads.
        val rewrites = text != original && YamlTree.readable(text)
        // The writer re-emits the whole tree: a file it would not print as it stands was laid out by someone else.
        val reformats = rewrites && YamlTree.print(YamlTree.parse(original)) != original
        val loaded = Loaded(value, if (rewrites) text else original, encoded)
        return Upgraded(loaded, fileVersion, changes, rewrites, versionAssumed = versionNode == null, reformats)
    }

    /** Adds the shipped entries of every [MergeDefaults] map that [tree] lacks; the defaults are decoded only when one has some. */
    private fun <T : Any> mergeDefaults(
        path: Path,
        tree: MappingNode,
        serializer: KSerializer<T>,
        options: ConfigOptions<T>,
        added: (String, Node) -> Unit,
    ) {
        val merger = ConfigDefaults(options.module) { text -> Placeholders.resolveLeniently(text, options.environment) }
        merger.merge(ConfigSchema.root(serializer.descriptor, options.module), tree, {
            val defaults = try {
                decode(YamlTree.emptyMapping(), serializer, options, DecodeContext(path.name, options.environment, options.module))
            } catch (invalid: ConfigDecodingException) {
                throw IllegalStateException(
                    "${serializer.descriptor.serialName} needs a valid default for every property to merge shipped entries: " +
                        invalid.failure.message,
                    invalid,
                )
            }
            YamlEncoding.encode(serializer, defaults, options.module) as MappingNode
        }, added)
    }

    private fun unknown(path: Path, key: UnknownKey) = InvalidConfig(
        path.name,
        key.path,
        key.line,
        "only keys the plugin reads",
        "the unknown key '${key.path}'",
        key.nearest?.let { "Did you mean '$it'? Rename or remove the key." } ?: "Check its spelling or remove it.",
    )

    private fun unwritable(path: Path) = InvalidConfig(
        path.name,
        "",
        null,
        "a file that can be written back",
        "a key or layout the YAML writer cannot reproduce",
        "Shorten keys over 128 characters and remove blank lines between a key and its value.",
    )

    /** Decodes [tree] and runs every check a load runs: annotations while decoding, then the validation rules. */
    fun <T : Any> decode(tree: MappingNode, serializer: KSerializer<T>, options: ConfigOptions<T>, context: DecodeContext): T {
        val value = ValueDecoder(context, tree, "", ignoredKeys = setOf(SculkConfig.VERSION_KEY)).decodeSerializableValue(serializer)
        val violations = Violations()
        try {
            options.validations.forEach { rule -> violations.rule(value) }
        } catch (rejected: IllegalArgumentException) {
            val problem = rejected.message?.trimEnd('.')?.let { "a problem: $it" } ?: "one a validation rule rejects"
            throw ConfigDecodingException(
                InvalidConfig(context.file, "", null, "a configuration the plugin accepts", problem, null, InvalidConfig.Source.RULE),
            )
        }
        val first = violations.problems.firstOrNull() ?: return value
        val more = (violations.problems.size - 1).takeIf { it > 0 }?.let { "$it more problem(s) after this one." }
        val line = YamlTree.find(tree, first.path)?.line()
        throw ConfigDecodingException(
            InvalidConfig(context.file, first.path, line, first.expected, first.received, more, InvalidConfig.Source.RULE),
        )
    }

    /** Sets the version key; a new one goes [first] in a new file and after the operator's keys otherwise. */
    private fun setVersion(tree: MappingNode, version: Int, first: Boolean) {
        val index = tree.value.indexOfFirst { YamlTree.keyOf(it) == SculkConfig.VERSION_KEY }
        val node = YamlEncoding.scalar(version.toString(), Tag.INT)
        if (index >= 0) {
            val previous = tree.value[index]
            if ((previous.valueNode as? ScalarNode)?.value?.toIntOrNull() == version) return
            YamlTree.copyComments(previous.valueNode, node)
            tree.value[index] = NodeTuple(previous.keyNode, node)
            return
        }
        val key = YamlEncoding.scalar(SculkConfig.VERSION_KEY).apply {
            blockComments = YamlEncoding.comments(listOf(VERSION_COMMENT), blankLineFirst = !first)
        }
        tree.value.add(if (first) 0 else tree.value.size, NodeTuple(key, node))
    }

    /**
     * Replaces [path] with [text] through [DurableFiles.replace], keeping the old file's permissions; a new
     * file is created owner-only when [ownerOnly].
     */
    fun write(
        path: Path,
        text: String,
        ownerOnly: Boolean = false,
        replace: (from: Path, to: Path) -> Unit = DurableFiles::moveAtomically,
    ) {
        // Security boundary: a file that will hold secrets is never created readable by others, not even for a moment.
        val permissions = DurableFiles.permissionsOf(path) ?: DurableFiles.OWNER_ONLY.takeIf { ownerOnly }
        DurableFiles.replace(path, text.toByteArray(Charsets.UTF_8), permissions, replace)
    }

    /** Whether a new file for [serializer] is created owner-only: when asked, or when the type holds a [ConfigSecret]. */
    @OptIn(SculkExperimental::class)
    private fun <T : Any> ownerOnly(serializer: KSerializer<T>, options: ConfigOptions<T>): Boolean =
        options.ownerOnly || ConfigSchema.holdsSecret(serializer.descriptor, options.module)

    private const val VERSION_COMMENT = "Used by the plugin to upgrade this file. Do not change it."
}
