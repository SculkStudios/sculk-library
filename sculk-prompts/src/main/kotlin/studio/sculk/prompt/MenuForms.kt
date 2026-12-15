@file:OptIn(SculkInternal::class)

package studio.sculk.prompt

import org.bukkit.entity.Player
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.inventory.MenuForm
import studio.sculk.inventory.MenuSession
import studio.sculk.inventory.MenuSpec
import studio.sculk.inventory.Menus
import studio.sculk.inventory.showAsForm
import studio.sculk.task.Answer

/** How a chest menu opens for a Bedrock player; see [Menus.show] with a mode. */
@SculkExperimental
public enum class BedrockMode {
    /** The chest menu, as for everyone else. */
    CHEST,

    /**
     * A Bedrock form per step: the menu's buttons, in slot order, each with its item's name and first lore line,
     * under the menu's `formBody`. Only for a player [Prompts.usesBedrockForms] is true for; everyone else, and every
     * player on a server without Floodgate, gets the chest menu.
     */
    FORM,
}

/**
 * Shows [menu] at [state] to [player] as [Menus.show] does, unless [bedrock] is [BedrockMode.FORM] and [prompts]
 * asks [player] through Bedrock forms: then each step of the menu is a form, whose choice runs the button's handler
 * exactly as a click would, and shows the state or menu that click led to, until a handler closes it or the player
 * closes the form. Returns the chest menu's session, or null when the menu is shown as forms. From any thread.
 *
 * ```kotlin
 * menus.show(player, voteMenu, state, bedrock = BedrockMode.FORM, prompts = Prompts(runtime))
 * ```
 */
@SculkExperimental
public fun <S : Any> Menus.show(player: Player, menu: MenuSpec<S>, state: S, bedrock: BedrockMode, prompts: Prompts): MenuSession<S>? {
    if (bedrock == BedrockMode.CHEST || !prompts.usesBedrockForms(player)) return show(player, menu, state)
    showAsForm(player, menu, state) { form -> (prompts.choose(player, form.toQuestion()) as? Answer.Given)?.value }
    return null
}

// The menu already rendered its texts for this player, so they enter the question as component placeholders.
internal fun MenuForm.toQuestion(): ChoiceQuestion<Int> {
    val form = this
    return choiceQuestion(TITLE) {
        values = buildMap {
            put(TITLE_VALUE, form.title)
            form.body?.let { put(BODY_VALUE, it) }
        }
        if (form.body != null) body = BODY
        form.buttons.forEachIndexed { index, label -> option(index, label, form.icons[index]) }
    }
}

private const val TITLE_VALUE = "menu_title"
private const val BODY_VALUE = "menu_body"
private const val TITLE = "<$TITLE_VALUE>"
private const val BODY = "<$BODY_VALUE>"
