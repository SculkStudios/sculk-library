package studio.sculk.resourcepack.model

import com.sun.management.ThreadMXBean
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.getOrThrow
import java.lang.management.ManagementFactory

class PackMergerTest {
    private fun contribution(owner: String, vararg files: Pair<String, String>) =
        PackContribution(owner, files.associate { (path, text) -> path to text.toByteArray() })

    private fun json(merged: MergedPack, path: String): String =
        JsonValue.parse(checkNotNull(merged.files[path])).getOrThrow().toJson(pretty = false)

    @Test
    fun `merging disjoint textures does not allocate a reference for every byte`() {
        val owners = List(2) { PackContribution("owner$it", mapOf("assets/x/textures/$it.png" to ByteArray(1024 * 1024))) }
        val bean = ManagementFactory.getPlatformMXBean(ThreadMXBean::class.java)
        PackMerger.merge(owners)
        val before = bean.currentThreadAllocatedBytes
        val merged = PackMerger.merge(owners)
        val allocated = bean.currentThreadAllocatedBytes - before
        assertEquals(2, merged.files.size)
        assertTrue(allocated < 1024 * 1024, "allocated $allocated bytes for two disjoint textures")
    }

    @Test
    fun `identical content merges once and colliding hashes keep the first owner and report the other`() {
        val path = "assets/x/textures/a.png"
        val first = byteArrayOf(0, 31)
        val second = byteArrayOf(1, 0)
        assertEquals(first.contentHashCode(), second.contentHashCode())
        val owners = listOf(first, first, second, second).mapIndexed { i, bytes -> PackContribution("owner$i", mapOf(path to bytes)) }
        val merged = PackMerger.merge(owners)
        assertSame(owners.first().files[path], merged.files[path])
        assertEquals("owner0", merged.conflicts.single().kept)
        assertEquals("owner2", merged.conflicts.single().dropped)
    }

    @Test
    fun `equal files merge silently and pack-mcmeta is left to whoever serves the pack`() {
        val merged = PackMerger.merge(
            listOf(
                contribution("a", "assets/x/models/m.json" to "{}", "pack.mcmeta" to "{}"),
                contribution("b", "assets/x/models/m.json" to "{}", "pack.mcmeta" to "{\"pack\":{}}"),
            ),
        )
        assertEquals(setOf("assets/x/models/m.json"), merged.files.keys)
        assertTrue(merged.conflicts.isEmpty())
    }

    @Test
    fun `two plugins' fonts concatenate and a character both draw is a conflict the first wins`() {
        val merged = PackMerger.merge(
            listOf(
                contribution("a", "assets/minecraft/font/default.json" to """{"providers":[{"type":"space","advances":{"\uf801":-1}}]}"""),
                contribution(
                    "b",
                    "assets/minecraft/font/default.json" to
                        """{"providers":[{"type":"space","advances":{"\uf801":-2}},{"type":"bitmap","file":"b:x.png","ascent":7,"chars":["\ue100"]}]}""",
                ),
            ),
        )
        assertEquals(
            """{"providers":[{"type":"space","advances":{"\uf801":-1}},{"type":"space","advances":{"\uf801":-2}},""" +
                """{"type":"bitmap","file":"b:x.png","ascent":7,"chars":["\ue100"]}]}""",
            json(merged, "assets/minecraft/font/default.json"),
        )
        assertEquals(1, merged.conflicts.size)
        assertEquals("a", merged.conflicts.single().kept)
        assertEquals("b", merged.conflicts.single().dropped)
        assertTrue(merged.requireNoConflicts() is SculkFailure.InvalidInput)
    }

    @Test
    fun `the shift font every plugin ships merges without a conflict`() {
        val shift = ShiftFont.font().toJsonValue().toJson()
        val merged = PackMerger.merge(
            listOf(
                contribution("a", "assets/sculk/font/shift.json" to shift),
                contribution(
                    "b",
                    "assets/sculk/font/shift.json" to shift,
                ),
            ),
        )
        assertTrue(merged.conflicts.isEmpty())
    }

    @Test
    fun `atlas sources unite without duplicates`() {
        val merged = PackMerger.merge(
            listOf(
                contribution(
                    "a",
                    "assets/minecraft/atlases/blocks.json" to """{"sources":[{"type":"directory","source":"a","prefix":"a/"}]}""",
                ),
                contribution(
                    "b",
                    "assets/minecraft/atlases/blocks.json" to
                        """{"sources":[{"type":"directory","source":"a","prefix":"a/"},{"type":"directory","source":"b","prefix":"b/"}]}""",
                ),
            ),
        )
        assertEquals(
            """{"sources":[{"type":"directory","source":"a","prefix":"a/"},{"type":"directory","source":"b","prefix":"b/"}]}""",
            json(merged, "assets/minecraft/atlases/blocks.json"),
        )
        assertTrue(merged.conflicts.isEmpty())
    }

    @Test
    fun `sound events and translations unite and a key defined differently is a conflict`() {
        val merged = PackMerger.merge(
            listOf(
                contribution(
                    "a",
                    "assets/minecraft/sounds.json" to """{"x":{"sounds":["a:x"]}}""",
                    "assets/minecraft/lang/en_us.json" to """{"k":"A"}""",
                ),
                contribution(
                    "b",
                    "assets/minecraft/sounds.json" to """{"y":{"sounds":["b:y"]}}""",
                    "assets/minecraft/lang/en_us.json" to """{"k":"B","l":"L"}""",
                ),
            ),
        )
        assertEquals("""{"x":{"sounds":["a:x"]},"y":{"sounds":["b:y"]}}""", json(merged, "assets/minecraft/sounds.json"))
        assertEquals("""{"k":"A","l":"L"}""", json(merged, "assets/minecraft/lang/en_us.json"))
        assertEquals(listOf("assets/minecraft/lang/en_us.json"), merged.conflicts.map { it.path })
    }

    @Test
    fun `any other file that differs is a conflict that keeps the first plugin's bytes`() {
        val merged = PackMerger.merge(
            listOf(contribution("a", "assets/x/models/m.json" to "{\"a\":1}"), contribution("b", "assets/x/models/m.json" to "{\"b\":1}")),
        )
        assertEquals("{\"a\":1}", String(checkNotNull(merged.files["assets/x/models/m.json"])))
        assertEquals("a", merged.conflicts.single().kept)
    }
}
