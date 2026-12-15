package studio.sculk.placeholderapi

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PapiTemplatesTest {
    @Test
    fun `percent placeholders in a template become papi tags`() {
        assertEquals(
            "<gray>Balance: <papi:'vault_eco_balance'>, rank <papi:'luckperms_primary_group_name'>",
            PlaceholderApiBridge.toTags("<gray>Balance: %vault_eco_balance%, rank %luckperms_primary_group_name%"),
        )
    }

    @Test
    fun `a relational percent placeholder becomes the relational tag`() {
        assertEquals("<papi_rel:'factions_relation'>", PlaceholderApiBridge.toTags("%rel_factions_relation%"))
    }

    @Test
    fun `percent signs that name no placeholder stay text`() {
        val template = "50% off, 20% more, %not a placeholder% and %nounderscore%"
        assertEquals(template, PlaceholderApiBridge.toTags(template))
    }

    @Test
    fun `a percent placeholder whose parameters could break the tag stays text`() {
        val template = "%player_it's% and %x_<red>%"
        assertEquals(template, PlaceholderApiBridge.toTags(template))
    }

    @Test
    fun `toPercent undoes toTags`() {
        val template = "Hi %player_name%, you are %rel_factions_relation% to them."
        assertEquals(template, PlaceholderApiBridge.toPercent(PlaceholderApiBridge.toTags(template)))
    }

    @Test
    fun `findPercent names the first percent placeholder or nothing`() {
        assertEquals("%server_online%", PlaceholderApiBridge.findPercent("Online: %server_online% of %server_max_players%"))
        assertNull(PlaceholderApiBridge.findPercent("No placeholders, 100% sure."))
    }
}
