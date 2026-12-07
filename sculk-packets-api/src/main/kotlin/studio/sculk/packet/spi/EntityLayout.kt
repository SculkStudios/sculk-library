package studio.sculk.packet.spi

import net.kyori.adventure.text.Component
import studio.sculk.annotation.SculkInternal
import studio.sculk.packet.EntityField
import studio.sculk.packet.EntityValues
import studio.sculk.version.MinecraftVersion

/** One metadata entry as the protocol carries it, for backends. Not API. */
@SculkInternal
public class WireEntry(public val index: Int, public val kind: WireKind, public val value: Any?) {
    override fun toString(): String = "$index:$kind=$value"
}

/** The serializers Sculk's modelled fields use. [OPTIONAL_COMPONENT] carries a nullable [Component]. Not API. */
@SculkInternal
public enum class WireKind { BYTE, BOOLEAN, OPTIONAL_COMPONENT, COMPONENT }

/**
 * Where each [EntityField] sits in the metadata of a given Minecraft version. Not API.
 *
 * Indices 0 to 5 are `Entity`'s own and have not moved since 1.9. Display indices follow the fields
 * `Display` and `TextDisplay` declare before them; they are proven per anchor by
 * `integration-tests/packets`, which reads what a real client decodes.
 */
@SculkInternal
public object EntityLayout {
    private const val FLAGS = 0
    private const val CUSTOM_NAME = 2
    private const val CUSTOM_NAME_VISIBLE = 3
    private const val SILENT = 4
    private const val NO_GRAVITY = 5

    /** The indices a metadata packet of any entity is decoded at, and a rewrite replaces. */
    public val DECODED: Set<Int> = setOf(FLAGS, CUSTOM_NAME, CUSTOM_NAME_VISIBLE, SILENT, NO_GRAVITY)

    private val FLOOR = MinecraftVersion.of(1, 21, 4)

    // Unchanged from 1.21.4 to 26.3 on every anchor the suite runs; a version that moves them gets a row here.
    private fun billboardIndex(version: MinecraftVersion?): Int = supported(version).let { 15 }

    private fun textIndex(version: MinecraftVersion?): Int = supported(version).let { 23 }

    private fun supported(version: MinecraftVersion?) {
        require(version == null || version >= FLOOR) { "Display metadata is mapped from $FLOOR; this server runs $version." }
    }

    /** [values] as wire entries for [version], flags folded into one byte. */
    public fun encode(values: EntityValues, version: MinecraftVersion?): List<WireEntry> {
        val entries = ArrayList<WireEntry>()
        if (EntityField.FLAGS.any(values::has)) {
            val bits = EntityField.FLAGS.filter { values.has(it) && values.value(it) }.fold(0) { acc, field -> acc or field.flagBit }
            entries += WireEntry(FLAGS, WireKind.BYTE, bits.toByte())
        }
        if (values.has(EntityField.CUSTOM_NAME)) {
            entries +=
                WireEntry(CUSTOM_NAME, WireKind.OPTIONAL_COMPONENT, values.value(EntityField.CUSTOM_NAME))
        }
        listOf(
            EntityField.CUSTOM_NAME_VISIBLE to CUSTOM_NAME_VISIBLE,
            EntityField.SILENT to SILENT,
            EntityField.NO_GRAVITY to NO_GRAVITY,
        ).forEach { (field, index) -> if (values.has(field)) entries += WireEntry(index, WireKind.BOOLEAN, values.value(field)) }
        if (values.has(EntityField.BILLBOARD)) {
            entries += WireEntry(billboardIndex(version), WireKind.BYTE, values.value(EntityField.BILLBOARD).ordinal.toByte())
        }
        if (values.has(EntityField.TEXT)) entries += WireEntry(textIndex(version), WireKind.COMPONENT, values.value(EntityField.TEXT))
        return entries
    }

    /** The base fields among [entries]; entries at other indices, or of an unexpected kind, are ignored. */
    public fun decode(entries: List<WireEntry>): EntityValues = EntityValues.of {
        for (entry in entries) {
            val value = entry.value
            when (entry.index) {
                FLAGS -> if (value is Byte) EntityField.FLAGS.forEach { set(it, value.toInt() and it.flagBit != 0) }
                CUSTOM_NAME -> if (entry.kind == WireKind.OPTIONAL_COMPONENT) set(EntityField.CUSTOM_NAME, value as? Component)
                CUSTOM_NAME_VISIBLE -> if (value is Boolean) set(EntityField.CUSTOM_NAME_VISIBLE, value)
                SILENT -> if (value is Boolean) set(EntityField.SILENT, value)
                NO_GRAVITY -> if (value is Boolean) set(EntityField.NO_GRAVITY, value)
            }
        }
    }

    /** The indices of the server's entries a rewrite to [encoded] drops: every decoded index, and every index it writes. */
    public fun replaced(encoded: List<WireEntry>): Set<Int> = DECODED + encoded.map { it.index }
}
