package studio.sculk.miniplaceholders

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TranslatableComponent
import net.kyori.adventure.text.minimessage.tag.Inserting
import net.kyori.adventure.text.minimessage.tag.PreProcess
import net.kyori.adventure.text.minimessage.tag.Tag

/**
 * Makes another expansion's tag safe to insert into a trusted template. An expansion's values often
 * carry what a player wrote, such as a nickname, so an untrusted one may add text and colour but
 * nothing a click, hover or shift-click could run, and its markup is shown, never parsed.
 */
internal object ImportedTags {
    fun sanitize(tag: Tag?, trusted: Boolean): Tag? = when {
        tag == null || trusted -> tag

        // A pre-processed tag is markup spliced into the template before parsing: shown as text instead.
        tag is PreProcess -> Tag.selfClosingInserting(Component.text(tag.value()))

        tag is Inserting -> inert(tag.value()).let { value ->
            if (tag.allowsChildren()) Tag.inserting(value) else Tag.selfClosingInserting(value)
        }

        // A modifying or directive tag rewrites the template around it, which only a trusted expansion may do.
        else -> null
    }

    /** [component] and everything inside it without click, hover or insertion. */
    fun inert(component: Component): Component {
        var stripped = component.style { it.clickEvent(null).hoverEvent(null).insertion(null) }.children(component.children().map(::inert))
        if (stripped is TranslatableComponent) stripped = stripped.arguments(stripped.arguments().map { inert(it.asComponent()) })
        return stripped
    }
}
