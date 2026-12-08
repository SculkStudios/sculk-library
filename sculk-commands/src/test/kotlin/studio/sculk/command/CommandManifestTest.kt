package studio.sculk.command

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CommandManifestTest {
    private val warp = command("warp", "w") {
        description = "Travel between \"warps\""
        val name = word("name").describe("Where to go")
        player { this[name] }
        literal("set") {
            permission = "warp.admin"
            description = "Set a warp here"
            word("name").also { executes {} }
        }
    }

    @Test
    fun `the JSON manifest lists every form, whoever may use it, with its permissions and arguments`() {
        assertEquals(
            """
            {
              "commands": [
                {"name": "warp", "aliases": ["w"], "description": "Travel between \"warps\"", "forms": [
                  {"usage": "/warp <name>", "description": "Travel between \"warps\"", "senders": ["player"], "permissions": [], "arguments": [{"name": "name", "expects": "a word", "optional": false, "description": "Where to go"}]},
                  {"usage": "/warp set <name>", "description": "Set a warp here", "senders": ["player", "console", "entity", "block", "remote", "other"], "permissions": ["warp.admin"], "arguments": [{"name": "name", "expects": "a word", "optional": false, "description": null}]}
                ]}
              ]
            }

            """.trimIndent(),
            CommandManifest(listOf(warp)).json(),
        )
    }

    @Test
    fun `the Markdown manifest is a table of forms per command`() {
        assertEquals(
            """
            ## /warp

            Aliases: `/w`

            Travel between "warps"

            | Usage | Description | Permission |
            | --- | --- | --- |
            | `/warp <name>` | Travel between "warps" | none |
            | `/warp set <name>` | Set a warp here | `warp.admin` |


            """.trimIndent(),
            CommandManifest(listOf(warp)).markdown(),
        )
    }
}
