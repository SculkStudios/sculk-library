package studio.sculk.resourcepack.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ItemModelsTest {
    private val blade = ResourceId.of("shop:item/blade")
    private val fire = ResourceId.of("shop:item/blade_fire")

    @Test
    fun `a plain model definition writes only the model and leaves default fields out`() {
        val definition = ItemModelDefinition(ItemModel.Model(blade))
        assertEquals(
            """
            {
              "model": {
                "type": "minecraft:model",
                "model": "shop:item/blade"
              }
            }
            """.trimIndent(),
            definition.toJsonValue().toJson(),
        )
    }

    @Test
    fun `nested select, condition, range and composite nodes write the 1-21-4 format in a fixed key order`() {
        val definition = ItemModelDefinition(
            ItemModel.Select(
                SelectProperty.customModelData(0),
                listOf(SelectCase.of(ItemModel.Model(fire, listOf(Tint.dye(0xFF0000))), "fire", "lava")),
                fallback = ItemModel.Condition(
                    ConditionProperty.usingItem(),
                    ItemModel.RangeDispatch(
                        RangeProperty.useDuration(),
                        listOf(RangeEntry(0.5, ItemModel.Model(blade))),
                        scale = 0.05,
                    ),
                    ItemModel.Composite(listOf(ItemModel.Model(blade), ItemModel.Empty)),
                ),
            ),
            handAnimationOnSwap = false,
            oversizedInGui = true,
            swapAnimationScale = 2.0,
        )
        assertEquals(
            """{"model":{"type":"minecraft:select","property":"minecraft:custom_model_data","index":0,""" +
                """"cases":[{"when":["fire","lava"],"model":{"type":"minecraft:model","model":"shop:item/blade_fire",""" +
                """"tints":[{"type":"minecraft:dye","default":16711680}]}}],""" +
                """"fallback":{"type":"minecraft:condition","property":"minecraft:using_item",""" +
                """"on_true":{"type":"minecraft:range_dispatch","property":"minecraft:use_duration","scale":0.05,""" +
                """"entries":[{"threshold":0.5,"model":{"type":"minecraft:model","model":"shop:item/blade"}}]},""" +
                """"on_false":{"type":"minecraft:composite","models":[{"type":"minecraft:model","model":"shop:item/blade"},""" +
                """{"type":"minecraft:empty"}]}}},""" +
                """"hand_animation_on_swap":false,"oversized_in_gui":true,"swap_animation_scale":2}""",
            definition.toJsonValue().toJson(pretty = false),
        )
    }

    @Test
    fun `a special model names its renderer and base model`() {
        val node = ItemModel.Special(
            SpecialModel.chest(ResourceId.of("shop:gold_chest"), openness = 0.5),
            ResourceId.of("minecraft:item/chest"),
        )
        assertEquals(
            """{"type":"minecraft:special","model":{"type":"minecraft:chest","texture":"shop:gold_chest","openness":0.5},""" +
                """"base":"minecraft:item/chest"}""",
            node.toJsonValue().toJson(pretty = false),
        )
    }

    @Test
    fun `a single select value is written alone and the bundle node has only its type`() {
        assertEquals(
            """{"when":"gui","model":{"type":"minecraft:bundle/selected_item"}}""",
            SelectCase.of(ItemModel.BundleSelectedItem, "gui").toJsonValue().toJson(pretty = false),
        )
    }

    @Test
    fun `a select case with no values and a non-finite threshold are refused`() {
        assertThrows<IllegalArgumentException> { SelectCase(emptyList(), ItemModel.Empty) }
        assertThrows<IllegalArgumentException> { RangeEntry(Double.NaN, ItemModel.Empty) }
    }
}
