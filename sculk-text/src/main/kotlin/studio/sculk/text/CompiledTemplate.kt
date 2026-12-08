package studio.sculk.text

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.NBTComponent
import net.kyori.adventure.text.SelectorComponent
import net.kyori.adventure.text.TranslatableComponent
import net.kyori.adventure.text.event.HoverEvent
import net.kyori.adventure.text.format.Style
import net.kyori.adventure.text.minimessage.Context
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.minimessage.tag.Inserting
import net.kyori.adventure.text.minimessage.tag.Tag
import net.kyori.adventure.text.minimessage.tag.resolver.ArgumentQueue
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import java.util.Collections
import java.util.IdentityHashMap
import java.util.function.Supplier

/**
 * A template parsed once, with every tag the render's resolver claimed left as a marker, so a later
 * render resolves only those tags and puts their components in place instead of parsing again.
 * Holds no value from any render. Immutable, so renders share it across threads.
 */
internal class CompiledTemplate private constructor(
    private val tree: Component,
    // Every name MiniMessage asked the render's resolver about, and whether it claimed it: a render
    // whose resolver answers differently would parse differently, so it parses in full.
    private val asked: Array<String>,
    private val claimed: BooleanArray,
    private val dynamics: Array<Dynamic>,
    private val markers: Map<String, Int>,
) {
    // The arguments as MiniMessage parsed them: values only, so a template holds nothing of the render that compiled it.
    private class Dynamic(val name: String, val arguments: List<Tag.Argument>)

    /** [resolver]'s render of the template, or null when it must be parsed in full: its tags or values differ in kind. */
    fun render(contexts: RenderContexts, resolver: TagResolver, tags: TagResolver): Component? {
        for (index in asked.indices) if (resolver.has(asked[index]) != claimed[index]) return null
        if (dynamics.isEmpty()) return tree
        val values = arrayOfNulls<Component>(dynamics.size)
        val resolved = contexts.during(tags) { context ->
            for (index in dynamics.indices) {
                val dynamic = dynamics[index]
                // A resolver that fails or refuses is left to the full parse, which reports it exactly as MiniMessage does.
                val tag = try {
                    resolver.resolve(dynamic.name, Arguments(dynamic.arguments), context)
                } catch (_: Exception) {
                    return@during false
                }
                values[index] = insertedBy(tag) ?: return@during false
            }
            true
        }
        return if (resolved) substitute(tree, values).compact() else null
    }

    private fun substitute(component: Component, values: Array<Component?>): Component {
        if (component is TranslatableComponent) {
            markers[component.key()]?.let { index ->
                val value = checkNotNull(values[index])
                // Compaction may have lifted the enclosing style onto the marker; the value keeps its own first.
                return if (component.style().isEmpty) value else value.style(value.style().merge(component.style(), IF_ABSENT))
            }
        }
        val children = component.children()
        if (children.isEmpty()) return component
        var replaced: MutableList<Component>? = null
        for (index in children.indices) {
            val child = children[index]
            val drawn = substitute(child, values)
            if (drawn !== child) (replaced ?: children.toMutableList().also { replaced = it })[index] = drawn
        }
        return replaced?.let(component::children) ?: component
    }

    companion object {
        private const val MARKER = "sculk.compiled.placeholder."
        private val IF_ABSENT = Style.Merge.Strategy.IF_ABSENT_ON_TARGET

        // Tags that change the text they enclose, letter by letter, so a value inside them must be parsed with them.
        private val MODIFYING = Regex("<\\s*(gradient|rainbow|transition|pride)\\b", RegexOption.IGNORE_CASE)

        /** Refused for good: the template cannot be compiled for any render, so it is always parsed in full. */
        val REFUSED = Any()

        /** The component a self-closing inserting tag puts in place, or null for any other kind of tag. */
        private fun insertedBy(tag: Tag?): Component? = (tag as? Inserting)?.takeIf { !it.allowsChildren() }?.value()

        /**
         * Parses [template] once with [resolver]'s tags as markers. Returns the [CompiledTemplate] and this render's
         * result, [REFUSED] when the template can never be compiled, or null when only this render cannot be, such as
         * a placeholder that failed; then the caller parses in full and keeps nothing.
         */
        fun compile(miniMessage: MiniMessage, template: String, resolver: TagResolver, others: TagResolver?): Any? {
            val recorder = Recorder(resolver)
            val tree = try {
                miniMessage.deserialize(template, if (others == null) recorder else TagResolver.resolver(recorder, others))
            } catch (_: Exception) {
                return null
            }
            when {
                recorder.transient -> return null
                recorder.refused || recorder.contexts.size > 1 -> return REFUSED
                modified(template, recorder.dynamics.keys.mapTo(HashSet()) { it.name }) -> return REFUSED
                hidesMarker(tree, recorder.markers.keys, inChildren = true) -> return REFUSED
            }
            val compiled = CompiledTemplate(
                tree,
                recorder.asked.keys.toTypedArray(),
                recorder.asked.values.toBooleanArray(),
                recorder.dynamics.keys.map { Dynamic(it.name, it.arguments) }.toTypedArray(),
                recorder.markers,
            )
            return Compiled(compiled, compiled.substitute(tree, recorder.values.toTypedArray()).compact())
        }

        /**
         * Whether one of [names] is written inside a tag that changes the text it encloses, from its opening to its
         * closing tag, or to the end when it is not closed: then the value must be parsed with it. A `</>` that may
         * close it sooner is ignored, which only refuses more.
         */
        private fun modified(template: String, names: Set<String>): Boolean {
            if (names.isEmpty()) return false
            for (open in MODIFYING.findAll(template)) {
                val tag = open.groupValues[1]
                val close = template.indexOf("</$tag", open.range.last, ignoreCase = true).let { if (it < 0) template.length else it }
                val inside = template.substring(open.range.last, close)
                if (names.any { inside.contains("<$it", ignoreCase = true) }) return true
            }
            return false
        }

        /**
         * Whether a marker sits anywhere substitution does not reach: in hover text, a translation argument or a
         * separator, where a tag such as `<hover>` parsed it, or with children of its own.
         */
        private fun hidesMarker(component: Component, markers: Set<String>, inChildren: Boolean): Boolean {
            if (component is TranslatableComponent && component.key() in markers) return !inChildren || component.children().isNotEmpty()
            val hover = component.hoverEvent()?.value()
            if (hover is Component && hidesMarker(hover, markers, inChildren = false)) return true
            if (hover is HoverEvent.ShowEntity && hover.name()?.let { hidesMarker(it, markers, inChildren = false) } == true) return true
            if (component is TranslatableComponent &&
                component.arguments().any { (it.value() as? Component)?.let { argument -> hidesMarker(argument, markers, false) } == true }
            ) {
                return true
            }
            val separator = (component as? NBTComponent<*, *>)?.separator() ?: (component as? SelectorComponent)?.separator()
            if (separator != null && hidesMarker(separator, markers, inChildren = false)) return true
            return component.children().any { hidesMarker(it, markers, inChildren) }
        }
    }

    /** A template compiled, with the render that compiled it. */
    class Compiled(val template: CompiledTemplate, val first: Component)

    // One tag as written: its name and the values of its arguments.
    private class Written(val name: String, val arguments: List<Tag.Argument>) {
        private val values = arguments.map(Tag.Argument::value)

        override fun equals(other: Any?): Boolean = other is Written && other.name == name && other.values == values

        override fun hashCode(): Int = 31 * name.hashCode() + values.hashCode()
    }

    /** Stands in for the render's resolver while compiling: records what MiniMessage asks and turns each claimed tag into a marker. */
    private class Recorder(private val real: TagResolver) : TagResolver {
        val asked = LinkedHashMap<String, Boolean>()
        val dynamics = LinkedHashMap<Written, Int>()
        val markers = HashMap<String, Int>()
        val values = ArrayList<Component>()
        val contexts: MutableSet<Context> = Collections.newSetFromMap(IdentityHashMap())
        var refused = false
        var transient = false

        override fun has(name: String): Boolean = asked.getOrPut(name) { real.has(name) }

        override fun resolve(name: String, arguments: ArgumentQueue, ctx: Context): Tag? {
            if (!has(name)) return null
            contexts += ctx
            val raw = buildList { while (arguments.hasNext()) add(arguments.pop()) }
            arguments.reset()
            val tag = try {
                real.resolve(name, arguments, ctx)
            } catch (failure: Exception) {
                transient = true
                throw failure
            }
            if (tag == null) {
                transient = true
                return null
            }
            val value = insertedBy(tag)
            if (value == null) {
                refused = true
                return tag
            }
            val index = dynamics.getOrPut(Written(name, raw)) {
                values += value
                dynamics.size
            }
            val key = MARKER + index
            markers[key] = index
            return Tag.selfClosingInserting(Component.translatable(key))
        }
    }

    /** A tag's arguments as a compiled template recorded them. */
    private class Arguments(private val values: List<Tag.Argument>) : ArgumentQueue {
        private var next = 0

        override fun pop(): Tag.Argument = (peek() ?: throw MissingArgument()).also { next++ }

        override fun popOr(errorMessage: String): Tag.Argument = pop()

        override fun popOr(errorMessage: Supplier<String>): Tag.Argument = pop()

        override fun peek(): Tag.Argument? = values.getOrNull(next)

        override fun hasNext(): Boolean = next < values.size

        override fun reset() {
            next = 0
        }
    }

    // A resolver asked for an argument the tag does not have: the render falls back to a full parse, which reports it.
    private class MissingArgument : RuntimeException(null, null, false, false)
}

/**
 * The [Context] compiled renders hand their resolvers. Adventure 5 seals `Context`, so it is a real one, made once by a
 * tiny parse; its tags are whatever [during] set for the render on this thread, so a resolver that parses nested text
 * through it sees that render's tags, exactly as in a full parse. It holds no render's resolver. Thread-safe.
 */
internal class RenderContexts(miniMessage: MiniMessage) {
    private val current = ThreadLocal<TagResolver?>()

    private val context: Context by lazy {
        var captured: Context? = null
        val capture = TagResolver.resolver(CAPTURE) { _, context ->
            captured = context
            Tag.selfClosingInserting(Component.empty())
        }
        miniMessage.deserialize("<$CAPTURE>", TagResolver.resolver(capture, Current()))
        checkNotNull(captured) { "MiniMessage resolved no tag in <$CAPTURE>" }
    }

    /** Runs [action] with the shared context resolving [tags] on this thread; nested renders restore the outer ones. */
    inline fun <T> during(tags: TagResolver, action: (Context) -> T): T {
        val outer = enter(tags)
        try {
            return action(context())
        } finally {
            exit(outer)
        }
    }

    fun enter(tags: TagResolver): TagResolver? = current.get().also { current.set(tags) }

    fun exit(outer: TagResolver?) {
        if (outer == null) current.remove() else current.set(outer)
    }

    fun context(): Context = context

    private inner class Current : TagResolver {
        override fun resolve(name: String, arguments: ArgumentQueue, ctx: Context): Tag? = current.get()?.resolve(name, arguments, ctx)

        override fun has(name: String): Boolean = current.get()?.has(name) ?: false
    }

    private companion object {
        const val CAPTURE = "sculk_render_context"
    }
}
