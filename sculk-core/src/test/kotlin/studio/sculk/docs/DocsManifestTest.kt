package studio.sculk.docs

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental

@OptIn(SculkExperimental::class)
class DocsManifestTest {
    @Test
    fun `the json has the shape a docs site reads, with history only where it is set`() {
        val manifest = DocsManifest.build {
            config(
                listOf(
                    DocsManifest.ConfigKey(
                        "config.yml",
                        "vote-party.required-votes",
                        "int",
                        50L,
                        "Votes needed to start a party.",
                        DocsHistory(since = "2.0.0"),
                    ),
                ),
            )
            permissions(listOf(DocsManifest.PermissionNode("votes.admin", "op", "Run admin commands.")))
            commands(listOf(DocsManifest.CommandForm("votes", listOf("v"), "/votes reload", "votes.admin", true, "Reload.")))
            placeholder("%votes_total%", "12", "int", "Votes \"cast\" today.")
        }
        assertEquals(
            """
            {
              "plugin": "votes",
              "version": "3.0.0",
              "source": "7fb7235",
              "config": [
                { "file": "config.yml", "key": "vote-party.required-votes", "type": "int", "default": 50, "description": "Votes needed to start a party.", "since": "2.0.0" }
              ],
              "permissions": [
                { "node": "votes.admin", "default": "op", "description": "Run admin commands.", "children": [] }
              ],
              "commands": [
                { "name": "votes", "aliases": ["v"], "usage": "/votes reload", "permission": "votes.admin", "console": true, "description": "Reload." }
              ],
              "placeholders": [
                { "key": "%votes_total%", "example": "12", "type": "int", "description": "Votes \"cast\" today." }
              ]
            }
            
            """.trimIndent(),
            manifest.json("votes", "3.0.0", "7fb7235"),
        )
    }

    @Test
    fun `an empty manifest still names every part, and a missing source is null`() {
        val json = DocsManifest.build {}.json("votes", "1.0", null)
        listOf("\"source\": null", "\"config\": []", "\"permissions\": []", "\"commands\": []", "\"placeholders\": []").forEach {
            assertTrue(it in json, "$it in $json")
        }
    }

    @Test
    fun `documenting one key, node, form or placeholder twice is a wiring bug`() {
        assertThrows<IllegalArgumentException> {
            DocsManifest.build {
                placeholder("%a%", "1", "int", null)
                placeholder("%a%", "2", "int", null)
            }
        }
        assertThrows<IllegalArgumentException> {
            DocsManifest.build {
                permissions(listOf(DocsManifest.PermissionNode("a.b", "op", null), DocsManifest.PermissionNode("a.b", "op", null)))
            }
        }
    }
}
