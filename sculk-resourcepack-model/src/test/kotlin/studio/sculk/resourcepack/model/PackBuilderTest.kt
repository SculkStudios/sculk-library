package studio.sculk.resourcepack.model

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.getOrThrow
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

class PackBuilderTest {
    // An image [width] x [height] with columns 0 until [inked] opaque.
    private fun png(width: Int, height: Int, inked: Int): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        for (x in 0 until inked) for (y in 0 until height) image.setRGB(x, y, 0xFF336699.toInt())
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }

    private fun text(pack: BuiltPack, path: String): String = String(checkNotNull(pack.read(path)), Charsets.UTF_8)

    @Test
    fun `a pack of every asset kind writes each file at its id's path`() {
        val built = PackBuilder("shop")
            .itemModel(ResourceId.of("shop:ruby"), ItemModelDefinition(ItemModel.Model(ResourceId.of("shop:item/ruby"))))
            .model(ResourceId.of("shop:item/ruby"), ModelFile.generated(ResourceId.of("shop:item/ruby")))
            .texture(ResourceId.of("shop:item/ruby"), png(16, 16, 16), TextureMeta.animation(2))
            .atlas(ResourceId.of("minecraft:blocks"), Atlas(listOf(AtlasSource.directory("shop", "shop/"))))
            .equipment(ResourceId.of("shop:ruby"), EquipmentModel.armour(ResourceId.of("shop:ruby")))
            .sound("ui.click", SoundEvent(listOf(Sound(ResourceId.of("shop:ui/click")))))
            .soundFile(ResourceId.of("shop:ui/click"), "OggS....".toByteArray())
            .language(Language("en_us", mapOf("item.shop.ruby" to "Ruby")))
            .language(Language("en_us", mapOf("item.shop.sapphire" to "Sapphire")))
            .build().getOrThrow()
        assertEquals(
            listOf(
                "assets/minecraft/atlases/blocks.json",
                "assets/shop/equipment/ruby.json",
                "assets/shop/items/ruby.json",
                "assets/shop/lang/en_us.json",
                "assets/shop/models/item/ruby.json",
                "assets/shop/sounds.json",
                "assets/shop/sounds/ui/click.ogg",
                "assets/shop/textures/item/ruby.png",
                "assets/shop/textures/item/ruby.png.mcmeta",
            ),
            built.paths,
        )
        assertEquals(
            "{\n  \"item.shop.ruby\": \"Ruby\",\n  \"item.shop.sapphire\": \"Sapphire\"\n}\n",
            text(built, "assets/shop/lang/en_us.json"),
        )
        assertEquals(
            "{\n  \"ui.click\": {\n    \"sounds\": [\n      \"shop:ui/click\"\n    ]\n  }\n}\n",
            text(built, "assets/shop/sounds.json"),
        )
    }

    @Test
    fun `glyphs get private-use characters in name order and the advance the client measures`() {
        val built = PackBuilder("hud")
            .texture(ResourceId.of("hud:font/heart"), png(8, 8, 5))
            .texture(ResourceId.of("hud:font/coin"), png(16, 16, 16))
            .glyph(GlyphSpec("heart", ResourceId.of("hud:font/heart.png"), ascent = 7))
            .glyph(GlyphSpec("coin", ResourceId.of("hud:font/coin.png"), ascent = 7, height = 8))
            .shiftFont()
            .build().getOrThrow()
        val glyphs = built.glyphs.glyphs
        assertEquals(listOf("coin", "heart"), glyphs.map { it.name })
        assertEquals(listOf(0xE000, 0xE001), glyphs.map { it.character.codePointAt(0) })
        // coin: 16 inked columns scaled to 8 pixels, plus one; heart: 5 inked columns, plus one.
        assertEquals(listOf(9, 6), glyphs.map { it.advance })
        assertEquals(ResourceId.of("hud:glyphs"), glyphs.first().font)
        assertEquals(ShiftFont.ID, built.glyphs.shiftFont)
        assertEquals(
            """{"providers":[{"type":"bitmap","file":"hud:font/coin.png","ascent":7,"chars":["\ue000"]},""" +
                """{"type":"bitmap","file":"hud:font/heart.png","ascent":7,"chars":["\ue001"]}]}""",
            JsonValue.parse(checkNotNull(built.read("assets/hud/font/glyphs.json"))).getOrThrow().toJson(pretty = false),
        )
        assertTrue(text(built, "assets/sculk/font/shift.json").contains("\"\\uf801\": -1"))
        assertTrue(text(built, "assets/sculk/font/shift.json").contains("\"\\uf82b\": 1024"))
    }

    @Test
    fun `the glyph manifest reads back what the builder wrote`() {
        val manifest =
            GlyphManifest(listOf(GlyphEntry("coin", ResourceId.of("hud:glyphs"), String(Character.toChars(0xE000)), 9)), ShiftFont.ID)
        val read = GlyphManifest.parse(manifest.toJsonValue().toJson()).getOrThrow()
        assertEquals(manifest.glyphs, read.glyphs)
        assertEquals(ShiftFont.ID, read.shiftFont)
        assertTrue(GlyphManifest.parse("""{"glyphs":{"x":{"font":"../a","char":"a","advance":1}}}""") is SculkFailure)
    }

    @Test
    fun `a glyph whose texture is missing fails the build instead of throwing`() {
        val result = PackBuilder("hud").glyph(GlyphSpec("heart", ResourceId.of("hud:font/heart.png"), ascent = 7)).build()
        assertTrue(result is SculkFailure.InvalidInput, result.toString())
    }

    @Test
    fun `the same path written twice with different content, an unsafe raw path and a fake PNG are refused`() {
        val builder = PackBuilder("shop").model(ResourceId.of("shop:a"), ModelFile.generated(ResourceId.of("shop:a")))
        builder.model(ResourceId.of("shop:a"), ModelFile.generated(ResourceId.of("shop:a")))
        assertThrows<IllegalArgumentException> { builder.model(ResourceId.of("shop:a"), ModelFile.generated(ResourceId.of("shop:b"))) }
        assertThrows<IllegalArgumentException> { builder.file("../evil.txt", byteArrayOf()) }
        assertThrows<IllegalArgumentException> { builder.file("pack.mcmeta", byteArrayOf()) }
        assertThrows<IllegalArgumentException> { builder.texture(ResourceId.of("shop:x"), "<html>".toByteArray()) }
        assertThrows<IllegalArgumentException> { builder.sound("ui.click", SoundEvent(emptyList()), namespace = "../x") }
    }

    @Test
    fun `a file over the size limit fails the build`() {
        val result = PackBuilder("shop", PackLimits(maxFileBytes = 4, maxTotalBytes = 4)).file("assets/shop/x.bin", ByteArray(5)).build()
        assertTrue(result is SculkFailure.InvalidInput)
    }

    @Test
    fun `the built pack hands out copies of its bytes`() {
        val built = PackBuilder("shop").file("assets/shop/x.bin", byteArrayOf(1)).build().getOrThrow()
        checkNotNull(built.read("assets/shop/x.bin"))[0] = 9
        assertArrayEquals(byteArrayOf(1), built.read("assets/shop/x.bin"))
        assertNull(built.read("missing"))
    }
}
