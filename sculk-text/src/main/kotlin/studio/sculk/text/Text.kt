package studio.sculk.text

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.ComponentLike
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.minimessage.tag.Tag
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import java.util.concurrent.ConcurrentHashMap

/**
 * The one place Sculk turns a template into a component.
 *
 * Templates are trusted: they come from code, configuration or translation files, and may contain
 * any MiniMessage. Values are not: a player name, a database row or another plugin's output enters
 * only as an unparsed placeholder, or as a component that is already built, so `<red>` in a value is
 * printed, not obeyed. Never substitute a value into a template before calling [render].
 *
 * [DEFAULT] is the renderer with the default theme; code that takes a `Text` defaults to it, so every
 * default render shares one expansion cache. Construct one only for another theme, MiniMessage or
 * cache size.
 */
@SculkStable
public class Text private constructor(
    /** The styles templates may use by name. */
    public val theme: Theme,
    internal val miniMessage: MiniMessage,
    private val cacheSize: Int,
    // Template tags installed by withGlyphs; kept apart from miniMessage so a custom one is used as given.
    private val glyphs: TagResolver?,
    // Where a template that loses a style to a placeholder is reported; null outside development mode.
    private val collisionWarnings: ((String) -> Unit)?,
) {
    /**
     * A renderer with [theme], parsing with [miniMessage] and keeping up to [cacheSize] expanded
     * templates; [DEFAULT] is the one with every default.
     */
    public constructor(
        theme: Theme,
        miniMessage: MiniMessage = MiniMessage.miniMessage(),
        cacheSize: Int = DEFAULT_CACHE_SIZE,
    ) : this(theme, miniMessage, cacheSize, null, DEVELOPMENT_WARNINGS)

    /**
     * What translations parse with: [miniMessage] with the glyph tags added. Adventure's translator
     * takes a MiniMessage rather than per-call tags, and a MiniMessage exposes only its tags and
     * strictness, so a custom one's pre- and post-processors do not apply to translated glyphs.
     */
    internal val translationMiniMessage: MiniMessage by lazy {
        val tags = glyphs ?: return@lazy miniMessage
        MiniMessage.builder().tags(TagResolver.resolver(miniMessage.tags(), tags)).strict(miniMessage.strict()).build()
    }

    // A template's Expansion, keyed by the template alone; or the text expanded with some styles hidden, keyed by both.
    private val expanded = BoundedCache<Any, Any>(cacheSize)

    // A template expanded, and the theme styles it names: only those can a render's placeholders hide.
    private class Expansion(val source: String, val styles: Array<String>)

    // Expanded templates parsed once with their placeholders as markers (CompiledTemplate), or REFUSED. Only for the
    // stock MiniMessage, whose tags are fixed: a custom one may carry tags whose output changes between renders.
    private val compiled: BoundedCache<String, Any>? = if (miniMessage === MiniMessage.miniMessage()) BoundedCache(cacheSize) else null
    private val contexts = RenderContexts(miniMessage)

    // Templates already reported, so each warns once; kept in development mode only.
    private val warned: MutableSet<String>? = collisionWarnings?.let { ConcurrentHashMap.newKeySet() }

    // The tags every render has besides its resolver's: the glyphs, and stand-ins for object tags Adventure lacks.
    private val others: TagResolver? = when {
        glyphs == null && OBJECTS -> null
        glyphs == null -> NO_OBJECTS
        OBJECTS -> glyphs
        else -> TagResolver.resolver(glyphs, NO_OBJECTS)
    }

    /** [template] with the theme's styles expanded into MiniMessage tags. */
    internal fun expand(template: String): String = expansion(template).source

    private fun expansion(template: String): Expansion =
        expanded.getOrPut(template) { Expansion(theme.expand(template), theme.namesIn(template)) } as Expansion

    /** [template] expanded for a render through [resolver]; a style whose name [resolver] also has is left to it. */
    private fun expand(template: String, resolver: TagResolver): String {
        val expansion = expansion(template)
        val styles = expansion.styles
        if (styles.none(resolver::has)) return expansion.source
        val hidden = styles.filterTo(HashSet(), resolver::has)
        return expanded.getOrPut(template to hidden) {
            collisionWarnings?.let { warn -> warnHidden(template, hidden, warn) }
            theme.expand(template, hidden)
        } as String
    }

    // Runs on an expansion cache miss in development mode only, so a production render never pays for it.
    private fun warnHidden(template: String, hidden: Set<String>, warn: (String) -> Unit) {
        val lost = theme.used(template, hidden)
        if (lost.isEmpty() || warned?.add(template) != true) return
        warn(
            "Template \"$template\" uses the theme style ${lost.joinToString { "<$it>" }}, but a placeholder of the same name " +
                "fills it, so the style is not applied. Rename the placeholder to keep the style.",
        )
    }

    /**
     * Renders [template] with [values] as placeholders: `render("<primary>Hi <name>", "name" to player.name)`.
     * A [ComponentLike] value is inserted as built; null renders as nothing; a [TextAction] or a
     * [TextHover] is a tag that puts its click or hover on the text it encloses, as in
     * `render("Vote <link>here</link>", "link" to TextActions.link(url))`; a [SculkResult] is a wiring slip
     * and throws [IllegalArgumentException], since it would show as `Success(...)`; anything else is its
     * string form, unparsed. A value named like a theme style takes that name for this render, so
     * `render("<value>", "value" to x)` shows x and the style is not applied: [Theme.collisions] finds such names
     * in a test, and in development mode the first render of each template that loses a style this way logs a
     * warning naming it. A name that is not
     * lower-case letters, digits, `_` or `-` throws [IllegalArgumentException].
     */
    public fun render(template: String, vararg values: Pair<String, Any?>): Component = render(template, resolverOf(values.asList()))

    /** Renders [template] with the entries of [values] as placeholders, exactly as the vararg overload does. */
    public fun render(template: String, values: Map<String, Any?>): Component = render(template, resolverOf(values))

    /**
     * Renders [template] with a resolver built elsewhere, such as a placeholder context. A tag
     * [resolver] has takes precedence over a theme style of the same name for this render.
     */
    public fun render(template: String, resolver: TagResolver): Component {
        val source = expand(template, resolver)
        val cache = compiled ?: return miniMessage.deserialize(source, tagsWith(resolver))
        // MiniMessage costs microseconds a line; a compiled template only resolves its placeholders again.
        when (val known = cache.get(source)) {
            is CompiledTemplate -> known.render(contexts, resolver, others)?.let { return it }

            null -> when (val made = CompiledTemplate.compile(miniMessage, source, resolver, others)) {
                is CompiledTemplate.Compiled -> {
                    cache.getOrPut(source) { made.template }
                    return made.first
                }

                CompiledTemplate.REFUSED -> cache.getOrPut(source) { made }
            }
        }
        return miniMessage.deserialize(source, tagsWith(resolver))
    }

    private fun tagsWith(resolver: TagResolver): TagResolver = if (others == null) resolver else TagResolver.resolver(resolver, others)

    /**
     * [values] as placeholders, read exactly as [render] reads them, to combine with another resolver:
     * `render(template, TagResolver.resolver(context, placeholders(values)))`. The last resolver that has a tag
     * answers it, so put the values last to have them win.
     */
    @SculkExperimental
    public fun placeholders(values: Map<String, Any?>): TagResolver = resolverOf(values)

    /** This renderer with a different theme, its MiniMessage and glyphs kept, and an empty cache. */
    public fun withTheme(theme: Theme): Text = Text(theme, miniMessage, cacheSize, glyphs, collisionWarnings)

    /**
     * This renderer with `<glyph:name>` and `<shift:N>` from [glyphs] in every template, its theme and
     * MiniMessage kept, and an empty cache. They are template tags like the theme's styles: placeholders
     * stay unparsed, so a value can never draw a glyph. A later call replaces the earlier glyphs.
     */
    @SculkExperimental
    public fun withGlyphs(glyphs: Glyphs): Text = Text(theme, miniMessage, cacheSize, glyphs.resolver(), collisionWarnings)

    /** This renderer reporting style collisions to [warn] instead of the development-mode log, or to nothing when null. */
    internal fun withCollisionWarnings(warn: ((String) -> Unit)?): Text = Text(theme, miniMessage, cacheSize, glyphs, warn)

    internal fun resolverOf(values: List<Pair<String, Any?>>): TagResolver {
        if (values.isEmpty()) return TagResolver.empty()
        return ValueTags(values.map { TagNames.requireValid(it.first, "Placeholder") }, values.map { tagOf(it.first, it.second) })
    }

    private fun resolverOf(values: Map<String, Any?>): TagResolver {
        if (values.isEmpty()) return TagResolver.empty()
        val names = ArrayList<String>(values.size)
        val tags = ArrayList<Tag>(values.size)
        for ((name, value) in values) {
            names += TagNames.requireValid(name, "Placeholder")
            tags += tagOf(name, value)
        }
        return ValueTags(names, tags)
    }

    @OptIn(SculkExperimental::class)
    private fun tagOf(name: String, value: Any?): Tag = when (value) {
        is ComponentLike -> Tag.selfClosingInserting(value)

        is TextAction -> value.tag()

        is TextHover -> Tag.styling(value.event)

        null -> Tag.selfClosingInserting(Component.empty())

        // Its string form is "Success(...)", which no player should read; forgetting to unwrap is a wiring slip.
        is SculkResult<*> -> throw IllegalArgumentException(
            "Placeholder '$name' is a ${if (value is SculkFailure) "failure" else "SculkResult"}, not a value: unwrap it " +
                "with getOrElse or getOrNull first, or for a link from a config file use TextActions.link(url).",
        )

        else -> Tag.selfClosingInserting(Component.text(value.toString()))
    }

    @SculkStable
    public companion object {
        /** Expanded templates a renderer keeps unless told otherwise. */
        public const val DEFAULT_CACHE_SIZE: Int = 512

        // SculkRuntime.DEVELOPMENT_PROPERTY, read by name: sculk-text sits below the platform API. Declared before
        // DEFAULT, whose construction reads it while the companion initialises.
        private val DEVELOPMENT_WARNINGS: ((String) -> Unit)? = if (System.getProperty("sculk.development").toBoolean()) {
            System.getLogger("studio.sculk.text").let { log -> { message: String -> log.log(System.Logger.Level.WARNING, message) } }
        } else {
            null
        }

        /**
         * The renderer with [Theme.DEFAULT], the standard MiniMessage and the default cache size: the
         * default wherever Sculk takes a `Text`, and what [mm] and [send] use. Thread-safe.
         */
        public val DEFAULT: Text = Text(Theme.DEFAULT)

        /**
         * Whether the server's Adventure can draw `<sprite:atlas:sprite>` icons and `<head:player>` faces
         * inside text: Paper 1.21.11 and every 26.x release can, 1.21.4 cannot. Where it cannot, those
         * tags render as nothing, so one template works on every version.
         */
        @SculkExperimental
        public val supportsObjects: Boolean get() = OBJECTS
    }
}

// Outside the companion, whose DEFAULT is constructed before its later fields are set.
private val OBJECTS: Boolean = try {
    Class.forName("net.kyori.adventure.text.ObjectComponent", false, Component::class.java.classLoader)
    true
} catch (_: ClassNotFoundException) {
    false
}

// Adventure before 4.25 has no object components and would print these tags as text.
private val NO_OBJECTS = TagResolver.resolver(setOf("sprite", "head")) { _, _ -> Tag.selfClosingInserting(Component.empty()) }

/**
 * A render's values as tags by name: what `TagResolver.resolver` over one `Placeholder` each resolves, without building
 * its map and a resolver per value on every render. Like that map it takes no arguments, and a name given twice resolves
 * to its last value.
 */
internal class ValueTags(private val names: List<String>, private val tags: List<Tag>) : TagResolver.WithoutArguments {
    override fun resolve(name: String): Tag? {
        val index = indexOf(name)
        return if (index < 0) null else tags[index]
    }

    override fun has(name: String): Boolean = indexOf(name) >= 0

    private fun indexOf(name: String): Int {
        var index = names.size - 1
        while (index >= 0 && names[index] != name) index--
        return index
    }
}

/**
 * A cache bounded to [capacity] entries that never locks on a hit. A full cache drops an arbitrary
 * entry to make room, which suits theme expansion: a miss costs little. Thread-safe.
 */
internal class BoundedCache<K : Any, V : Any>(private val capacity: Int) {
    private val entries = ConcurrentHashMap<K, V>()

    val size: Int get() = entries.size

    fun get(key: K): V? = entries[key]

    fun getOrPut(key: K, compute: () -> V): V {
        entries[key]?.let { return it }
        val value = compute()
        if (capacity <= 0) return value
        // Racing writers may each make room and then insert, so the size can pass capacity by at most their number.
        while (entries.size >= capacity) {
            val dropped = entries.keys.firstOrNull() ?: break
            entries.remove(dropped)
        }
        return entries.putIfAbsent(key, value) ?: value
    }
}
