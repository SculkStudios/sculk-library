package studio.sculk.config.admin

import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.config.Range
import studio.sculk.config.SculkConfig
import studio.sculk.getOrThrow
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

@Serializable
data class ClickSettings(val open: Boolean = true, @Range(min = 1, max = 54) val slots: Int = 27, val title: String = "Shop")

/** How the fallback menu turns clicks into saves. */
class ConfigAdminClicksTest {
    @TempDir
    lateinit var directory: Path

    private val lock = Any()

    @Test
    fun `two quick clicks make two steps, each from the value the file holds when it saves`() {
        val config = SculkConfig.load<ClickSettings>(directory.resolve("shop.yml")).getOrThrow()
        // Both clicks land on the page drawn before either save, as two quick clicks do.
        repeat(2) { applyClick(config, "slots", down = false, large = false, lock)?.getOrThrow() }
        repeat(2) { applyClick(config, "open", down = false, large = false, lock)?.getOrThrow() }
        assertEquals(29, config.value.slots)
        assertEquals(true, config.value.open, "flipped twice")
    }

    @Test
    fun `concurrent clicks on one setting never undo one another`() {
        val config = SculkConfig.load<ClickSettings>(directory.resolve("shop.yml")).getOrThrow()
        val start = CountDownLatch(1)
        val threads = List(8) {
            thread {
                start.await()
                applyClick(config, "slots", down = false, large = false, lock)?.getOrThrow()
            }
        }
        start.countDown()
        threads.forEach { it.join(TIMEOUT_MILLIS) }
        assertEquals(35, config.value.slots)
    }

    @Test
    fun `a click on a setting a click cannot edit saves nothing`() {
        val config = SculkConfig.load<ClickSettings>(directory.resolve("shop.yml")).getOrThrow()
        assertNull(applyClick(config, "title", down = false, large = false, lock))
        assertNull(applyClick(config, "missing", down = false, large = false, lock))
    }

    private companion object {
        const val TIMEOUT_MILLIS = 10_000L
    }
}
