package studio.sculk.config

import com.code_intelligence.jazzer.junit.FuzzTest
import kotlinx.serialization.Serializable
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.fuzz.text
import studio.sculk.fuzz.withinBudget
import java.nio.file.Files
import kotlin.io.path.deleteIfExists
import kotlin.io.path.writeText

@Serializable
enum class Mode { SURVIVAL, CREATIVE }

@Serializable
data class Database(val host: String = "localhost", val port: Int = 3306, val pool: Short = 10, val ssl: Boolean = false)

@Serializable
data class Fuzzed(
    val name: String = "server",
    val mode: Mode = Mode.SURVIVAL,
    val rate: Double = 0.5,
    val limit: Long = 100,
    val prefix: Char = '!',
    val motd: String? = null,
    val database: Database = Database(),
    val worlds: List<String> = listOf("world"),
    val costs: Map<String, Int> = mapOf("home" to 10),
    val backups: List<Database> = emptyList(),
)

class ConfigFileFuzzTest {
    private val file = Files.createTempFile("sculk-fuzz", ".yml").also { it.toFile().deleteOnExit() }

    init {
        // One load before any input, so the YAML engine's one-time setup is not charged to the first input's budget.
        file.writeText("name: warm\n")
        SculkConfig.load<Fuzzed>(file)
    }

    @FuzzTest
    fun `owner files load the same twice or fail as invalid config`(input: ByteArray) {
        file.writeText(text(input))
        when (val loaded = withinBudget { SculkConfig.load<Fuzzed>(file) }) {
            is SculkResult.Success -> {
                // Loading adds the keys the file lacked; reading that file again must give the same settings.
                val again = withinBudget { SculkConfig.load<Fuzzed>(file) }
                check(again is SculkResult.Success && again.value.value == loaded.value.value) { "The written-back file reads as $again." }
            }

            is SculkFailure -> check(loaded is InvalidConfig || loaded is SculkFailure.OperationFailed) { "Unexpected failure $loaded" }
        }
        file.deleteIfExists()
    }
}
