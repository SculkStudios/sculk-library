package studio.sculk.resourcepack.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class AssetsTest {
    private fun compact(value: JsonValue): String = value.toJson(pretty = false)

    @Test
    fun `a generated item model names its parent and its one layer`() {
        assertEquals(
            """{"parent":"minecraft:item/generated","textures":{"layer0":"shop:item/ruby"}}""",
            compact(ModelFile.generated(ResourceId.of("shop:item/ruby")).toJsonValue()),
        )
    }

    @Test
    fun `extra model members follow parent and textures in their own order`() {
        val model = ModelFile(
            ResourceId.of("minecraft:block/cube_all"),
            mapOf("all" to ResourceId.of("shop:block/ore")),
            JsonObject.of("gui_light" to "front".json()),
        )
        assertEquals(
            """{"parent":"minecraft:block/cube_all","textures":{"all":"shop:block/ore"},"gui_light":"front"}""",
            compact(model.toJsonValue()),
        )
        assertThrows<IllegalArgumentException> { ModelFile(extra = JsonObject.of("parent" to "x".json())) }
    }

    @Test
    fun `an atlas writes each source with its type first`() {
        val atlas = Atlas(
            listOf(
                AtlasSource.directory("item", "item/"),
                AtlasSource.single(ResourceId.of("shop:item/ruby")),
                AtlasSource.filter(namespace = "shop", path = "item/old_.*"),
            ),
        )
        assertEquals(
            """{"sources":[{"type":"minecraft:directory","source":"item","prefix":"item/"},""" +
                """{"type":"minecraft:single","resource":"shop:item/ruby"},""" +
                """{"type":"minecraft:filter","pattern":{"namespace":"shop","path":"item/old_.*"}}]}""",
            compact(atlas.toJsonValue()),
        )
    }

    @Test
    fun `font providers escape private-use characters and leave default fields out`() {
        val font = Font(
            listOf(
                FontProvider.Bitmap(ResourceId.of("shop:font/coin.png"), 7, listOf(String(Character.toChars(0xE000)))),
                FontProvider.Space(mapOf(0xF801 to -1.0, 0x20 to 4.0)),
                FontProvider.TrueType(ResourceId.of("shop:inter.ttf"), size = 9.0, shiftX = 0.5),
                FontProvider.Reference(ResourceId.of("minecraft:default")),
            ),
        )
        assertEquals(
            """{"providers":[{"type":"bitmap","file":"shop:font/coin.png","ascent":7,"chars":["\ue000"]},""" +
                """{"type":"space","advances":{" ":4,"\uf801":-1}},""" +
                """{"type":"ttf","file":"shop:inter.ttf","size":9,"oversample":1,"shift":[0.5,0]},""" +
                """{"type":"reference","id":"minecraft:default"}]}""",
            compact(font.toJsonValue()),
        )
    }

    @Test
    fun `bitmap rows of different lengths and an ascent above the height are refused`() {
        assertThrows<IllegalArgumentException> { FontProvider.Bitmap(ResourceId.of("a:b.png"), 7, listOf("ab", "c")) }
        assertThrows<IllegalArgumentException> { FontProvider.Bitmap(ResourceId.of("a:b.png"), 9, listOf("a")) }
    }

    @Test
    fun `an equipment model writes layers by type and names the textures it needs`() {
        val model = EquipmentModel(
            mapOf(
                EquipmentLayerType.WINGS to listOf(EquipmentLayer(ResourceId.of("shop:cape"), usePlayerTexture = true)),
                EquipmentLayerType.HUMANOID to listOf(EquipmentLayer(ResourceId.of("shop:ruby"), dyeable = true, undyedRgb = 0x112233)),
            ),
        )
        assertEquals(
            """{"layers":{"humanoid":[{"texture":"shop:ruby","dyeable":{"color_when_undyed":1122867}}],""" +
                """"wings":[{"texture":"shop:cape","use_player_texture":true}]}}""",
            compact(model.toJsonValue()),
        )
        assertEquals(listOf("assets/shop/textures/entity/equipment/humanoid/ruby.png"), model.textureFiles)
    }

    @Test
    fun `a sound at its defaults is its name and one with settings is an object`() {
        val event = SoundEvent(
            listOf(Sound(ResourceId.of("shop:ui/click")), Sound(ResourceId.of("shop:music/theme"), volume = 0.5, stream = true)),
            subtitle = "subtitles.shop.click",
        )
        assertEquals(
            """{"subtitle":"subtitles.shop.click","sounds":["shop:ui/click",""" +
                """{"name":"shop:music/theme","volume":0.5,"stream":true}]}""",
            compact(event.toJsonValue()),
        )
    }

    @Test
    fun `a language file is sorted by key and its locale is checked`() {
        assertEquals(
            """{"a.key":"A","b.key":"B \"quoted\""}""",
            compact(Language("en_us", mapOf("b.key" to "B \"quoted\"", "a.key" to "A")).toJsonValue()),
        )
        assertThrows<IllegalArgumentException> { Language("../en_us", emptyMap()) }
    }
}
