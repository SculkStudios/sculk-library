@file:OptIn(SculkExperimental::class)

package studio.sculk.config

import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import studio.sculk.docs.DocsHistory
import studio.sculk.docs.DocsManifest

@Serializable
data class PartyDocs(
    @Comment("Votes needed to start a party.")
    @ConfigHistory(since = "2.0.0")
    val requiredVotes: Int = 50,
    @Comment("Whether a party", "announces itself.")
    val announce: Boolean = true,
    val chance: Double = 0.5,
    val mode: Mode = Mode.SURVIVAL,
    @ConfigHistory(deprecated = "required-votes", removed = "4.0.0")
    val legacyGoal: String? = null,
)

@Serializable
data class RewardDocs(val item: String = "diamond", val weight: Int = 1)

@Serializable
data class VotesDocs(
    val party: PartyDocs = PartyDocs(),
    val rewards: List<RewardDocs> = listOf(RewardDocs("emerald", 3)),
    val menus: Map<String, RewardDocs> = mapOf("main" to RewardDocs()),
    val sites: List<String> = listOf("planet", "topg"),
    val token: ConfigSecret = Secret("hunter2"),
    val storage: ShopStorage = ShopStorage(),
)

/** The config part of the docs manifest, from a serializer and its defaults alone. */
class ConfigDocsTest {
    private val keys = DocsManifest.build { config("votes.yml", VotesDocs.serializer(), VotesDocs()) }.config.associateBy { it.key }

    @Test
    fun `each setting is documented at its dotted key with its type, typed default and comment`() {
        val required = keys.getValue("party.required-votes")
        assertEquals("votes.yml", required.file)
        assertEquals("int", required.type)
        assertEquals(50L, required.default)
        assertEquals("Votes needed to start a party.", required.description)
        assertEquals(DocsHistory(since = "2.0.0"), required.history)
        assertEquals("Whether a party announces itself.", keys.getValue("party.announce").description)
        assertEquals(true, keys.getValue("party.announce").default)
        assertEquals(0.5, keys.getValue("party.chance").default)
        assertEquals("decimal", keys.getValue("party.chance").type)
        assertEquals("choice", keys.getValue("party.mode").type)
        assertEquals("survival", keys.getValue("party.mode").default)
        assertEquals(DocsHistory(deprecated = "required-votes", removed = "4.0.0"), keys.getValue("party.legacy-goal").history)
        assertNull(keys.getValue("party.legacy-goal").default)
    }

    @Test
    fun `lists and maps are one key with their default entries, and the settings of an entry follow`() {
        assertEquals("list", keys.getValue("rewards").type)
        assertEquals(listOf(mapOf("item" to "emerald", "weight" to 3L)), keys.getValue("rewards").default)
        assertEquals("int", keys.getValue("rewards[].weight").type)
        assertNull(keys.getValue("rewards[].weight").default)
        assertEquals("map", keys.getValue("menus").type)
        assertEquals("string", keys.getValue("menus.*.item").type)
        assertEquals(listOf("planet", "topg"), keys.getValue("sites").default)
        assertFalse("sites[]" in keys, "a list of plain values has no entry keys")
    }

    @Test
    fun `no secret reaches the manifest, alone or inside a section`() {
        assertEquals("secret", keys.getValue("token").type)
        assertNull(keys.getValue("token").default)
        assertNull(keys.getValue("storage.password").default)
        assertEquals("localhost", keys.getValue("storage.host").default)
        assertFalse(
            DocsManifest.build { config("votes.yml", VotesDocs.serializer(), VotesDocs()) }.json("v", "1", null).contains("hunter2"),
        )
    }
}
