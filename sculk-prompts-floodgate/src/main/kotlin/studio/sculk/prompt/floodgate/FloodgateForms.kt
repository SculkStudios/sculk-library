package studio.sculk.prompt.floodgate

import org.geysermc.cumulus.form.CustomForm
import org.geysermc.cumulus.form.ModalForm
import org.geysermc.cumulus.form.SimpleForm
import org.geysermc.cumulus.response.CustomFormResponse
import org.geysermc.cumulus.response.ModalFormResponse
import org.geysermc.cumulus.response.SimpleFormResponse
import org.geysermc.floodgate.api.FloodgateApi
import java.util.UUID
import java.util.function.Consumer

/** [BedrockForms] through Floodgate; loaded by name only once Floodgate and Cumulus are present. */
internal class FloodgateForms : BedrockForms {
    // Null until Floodgate has enabled; the loader reports that as a missing integration.
    private val api: FloodgateApi = checkNotNull(FloodgateApi.getInstance()) { "Floodgate has not enabled yet." }

    override fun text(player: UUID, form: TextForm, answered: (String?) -> Unit): Boolean =
        api.sendForm(player, CumulusForms.text(form, answered))

    override fun confirm(player: UUID, form: ConfirmForm, answered: (Boolean?) -> Unit): Boolean =
        api.sendForm(player, CumulusForms.confirm(form, answered))

    override fun choose(player: UUID, form: ChoiceForm, answered: (Int?) -> Unit): Boolean =
        api.sendForm(player, CumulusForms.choose(form, answered))

    override fun close(player: UUID) {
        api.closeForm(player)
    }
}

/** The Cumulus forms each question becomes; each answers once, null for a closed or invalid response. */
internal object CumulusForms {
    fun text(form: TextForm, answered: (String?) -> Unit): CustomForm {
        val builder = CustomForm.builder().title(form.title)
        form.problem?.let { builder.label(it) }
        // The response counts every component, labels included, so the field is the last one.
        val field = if (form.problem == null) 0 else 1
        return builder
            .input(form.label, "", form.initial)
            .validResultHandler(Consumer { response: CustomFormResponse -> answered(response.asInput(field).orEmpty()) })
            .closedOrInvalidResultHandler(Runnable { answered(null) })
            .build()
    }

    fun confirm(form: ConfirmForm, answered: (Boolean?) -> Unit): ModalForm = ModalForm.builder()
        .title(form.title)
        .content(form.body)
        .button1(form.yes)
        .button2(form.no)
        .validResultHandler(Consumer { response: ModalFormResponse -> answered(response.clickedFirst()) })
        .closedOrInvalidResultHandler(Runnable { answered(null) })
        .build()

    fun choose(form: ChoiceForm, answered: (Int?) -> Unit): SimpleForm {
        val builder = SimpleForm.builder().title(form.title).content(form.content)
        form.options.forEach { builder.button(it) }
        return builder
            .validResultHandler(Consumer { response: SimpleFormResponse -> answered(response.clickedButtonId()) })
            .closedOrInvalidResultHandler(Runnable { answered(null) })
            .build()
    }
}
