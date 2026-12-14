package studio.sculk.text

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import studio.sculk.annotation.SculkExperimental

/**
 * The text of this component and its children with every style, click and hover dropped:
 * `reply.message().toPlainText()` for what a player typed, or a rendered line in a test.
 *
 * Nothing here translates: a translatable component gives its key rather than the translation, so
 * render it for a locale first to read the translation.
 */
@SculkExperimental
public fun Component.toPlainText(): String = PlainTextComponentSerializer.plainText().serialize(this)
