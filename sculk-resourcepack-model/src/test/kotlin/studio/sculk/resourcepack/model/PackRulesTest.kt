package studio.sculk.resourcepack.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.diagnostics.Severity

class PackRulesTest {
    private val v1214 = PackFormatTable.formatOf("1.21.4")
    private val v263 = PackFormatTable.formatOf("26.3")
    private val v264 = PackFormatTable.formatOf("26.4")

    private fun rules(min: PackFormatNumber, max: PackFormatNumber, vararg files: Pair<String, String>): List<String> = PackRules.check(
        files.associate { (path, text) ->
            path to text.toByteArray()
        },
        min,
        max,
    ).map { "${it.rule} ${it.severity} ${it.path}" }

    private fun item(node: String) = "assets/x/items/a.json" to """{"model":$node}"""

    @Test
    fun `removed special models are errors for a pack that reaches 26-2 and fine for one that ends before`() {
        val bed = item("""{"type":"minecraft:special","model":{"type":"minecraft:bed","texture":"x:y"},"base":"x:b"}""")
        assertEquals(listOf("PR001 ERROR assets/x/items/a.json"), rules(v1214, v263, bed))
        assertEquals(emptyList<String>(), rules(v1214, PackFormatTable.formatOf("26.1.2"), bed))
    }

    @Test
    fun `a map_color tint nested in a condition is an error from 26-3`() {
        val tinted = item(
            """{"type":"condition","property":"broken","on_true":{"type":"empty"},""" +
                """"on_false":{"type":"model","model":"x:m","tints":[{"type":"minecraft:map_color","default":0}]}}""",
        )
        assertEquals(listOf("PR002 ERROR assets/x/items/a.json"), rules(v1214, v263, tinted))
        assertEquals(emptyList<String>(), rules(v1214, PackFormatTable.formatOf("26.2"), tinted))
    }

    @Test
    fun `the component property is an error when the pack still reaches 1-21-4`() {
        val component = item("""{"type":"select","property":"minecraft:component","component":"x:y","cases":[]}""")
        assertEquals(listOf("PR003 ERROR assets/x/items/a.json"), rules(v1214, v263, component))
        assertEquals(emptyList<String>(), rules(PackFormatTable.formatOf("1.21.5"), v263, component))
    }

    @Test
    fun `newer item model fields and the on_shelf context warn for older clients`() {
        val definition = "assets/x/items/a.json" to
            """{"model":{"type":"select","property":"display_context","cases":[{"when":["gui","on_shelf"],""" +
            """"model":{"type":"model","model":"x:m","transformation":{}}}]},"oversized_in_gui":true,"swap_animation_scale":2}"""
        assertEquals(
            listOf("PR004 WARNING", "PR004 WARNING", "PR005 WARNING", "PR004 WARNING"),
            rules(v1214, v263, definition).map {
                it.substringBeforeLast(' ')
            },
        )
    }

    @Test
    fun `an overlay that ends before the removal keeps an old model without an error`() {
        val mcmeta = "pack.mcmeta" to """{"pack":{},"overlays":{"entries":[{"directory":"old","min_format":46,"max_format":[75,0]}]}}"""
        val bed = "old/assets/x/items/a.json" to """{"model":{"type":"special","model":{"type":"bed","texture":"x:y"},"base":"x:b"}}"""
        assertEquals(emptyList<String>(), rules(v1214, v263, mcmeta, bed))
    }

    @Test
    fun `an overlay reaching outside the pack's formats warns`() {
        val mcmeta = "pack.mcmeta" to """{"pack":{},"overlays":{"entries":[{"directory":"new","formats":[46,200]}]}}"""
        assertEquals(listOf("PR014 WARNING pack.mcmeta"), rules(v1214, v263, mcmeta))
    }

    @Test
    fun `26-4 removals in sounds and reserved language keys warn only when the pack reaches 26-4`() {
        val sounds = "assets/x/sounds.json" to """{"quiet":{"sounds":["minecraft:intentionally_empty"]}}"""
        val lang = "assets/x/lang/en_us.json" to """{"menu.custom_options.title":"x","other":"y"}"""
        assertEquals(
            listOf("PR007 WARNING assets/x/lang/en_us.json", "PR006 WARNING assets/x/sounds.json"),
            rules(v1214, v264, sounds, lang),
        )
        assertEquals(emptyList<String>(), rules(v1214, v263, sounds, lang))
    }

    @Test
    fun `shaders outside an overlay, old mipmap fields and old palette paths warn`() {
        val found = rules(
            v1214,
            v263,
            "assets/minecraft/shaders/core/rendertype_text.fsh" to "void main() {}",
            "assets/x/textures/block/a.png.mcmeta" to """{"texture":{"darkened_cutout_mipmap":true}}""",
            "assets/x/textures/trims/color_palettes/ruby.png" to "",
        )
        assertEquals(
            listOf(
                "PR008 WARNING assets/minecraft/shaders/core/rendertype_text.fsh",
                "PR009 WARNING assets/x/textures/block/a.png.mcmeta",
                "PR010 WARNING assets/x/textures/trims/color_palettes/ruby.png",
            ),
            found,
        )
    }

    @Test
    fun `a ragged bitmap grid is an error and a character defined twice in one font warns`() {
        val font = "assets/x/font/f.json" to
            """{"providers":[{"type":"bitmap","file":"x:a.png","ascent":7,"chars":["xy","z"]},""" +
            """{"type":"space","advances":{"a":1}},{"type":"space","advances":{"a":2}}]}"""
        val findings = PackRules.check(mapOf(font.first to font.second.toByteArray()), v1214, v263)
        assertEquals(listOf("PR011", "PR012"), findings.map { it.rule })
        assertEquals(Severity.ERROR, findings.first().severity)
        assertTrue(findings.last().message.contains("U+0061"))
    }

    @Test
    fun `a clean pack has no findings`() {
        val pack = PackBuilder("x")
            .itemModel(ResourceId.of("x:a"), ItemModelDefinition(ItemModel.Model(ResourceId.of("x:item/a"))))
            .shiftFont()
            .build()
        val files = (pack as studio.sculk.SculkResult.Success).value.files
        assertEquals(emptyList<PackFinding>(), PackRules.check(files, v1214, v264))
    }
}
