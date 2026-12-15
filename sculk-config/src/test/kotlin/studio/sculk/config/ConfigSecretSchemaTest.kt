package studio.sculk.config

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.modules.EmptySerializersModule
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.Secret

@Serializable
data class TokenList(val tokens: List<ConfigSecret> = emptyList())

@Serializable
data class OptionalSecret(val password: ConfigSecret? = null)

@Serializable
data class Tree(val name: String = "", val children: List<Tree> = emptyList())

@Serializable
sealed interface Sink {
    @Serializable
    data class Webhook(val url: ConfigSecret = Secret("")) : Sink

    @Serializable
    data class Log(val level: String = "info") : Sink
}

@Serializable
data class Sinks(val sink: Sink = Sink.Log())

class ConfigSecretSchemaTest {
    private fun holdsSecret(descriptor: kotlinx.serialization.descriptors.SerialDescriptor) =
        ConfigSchema.holdsSecret(descriptor, EmptySerializersModule())

    @Test
    fun `a secret is found in a list, a map, a nullable property and a sealed subtype`() {
        assertTrue(holdsSecret(TokenList.serializer().descriptor))
        assertTrue(holdsSecret(ReceiverSettings.serializer().descriptor))
        assertTrue(holdsSecret(OptionalSecret.serializer().descriptor))
        assertTrue(holdsSecret(Sinks.serializer().descriptor))
    }

    @Test
    fun `a type of plain values and lists of text holds no secret`() {
        assertFalse(holdsSecret(MenuSettings.serializer().descriptor))
        assertFalse(holdsSecret(String.serializer().descriptor))
    }

    @Test
    fun `a recursive type is walked once and holds no secret`() {
        assertFalse(holdsSecret(Tree.serializer().descriptor))
    }
}
