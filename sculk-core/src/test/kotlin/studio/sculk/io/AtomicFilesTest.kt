package studio.sculk.io

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import java.nio.channels.ClosedByInterruptException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileSystemException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText

@OptIn(SculkExperimental::class)
class AtomicFilesTest {
    @TempDir
    lateinit var folder: Path

    private fun posix() = assumeTrue("posix" in FileSystems.getDefault().supportedFileAttributeViews(), "no POSIX permissions here")

    @Test
    fun `a replace creates the file and its folders and leaves nothing beside it`() {
        val target = folder.resolve("reports/doctor.json")

        assertEquals(target, AtomicFiles.replace(target, "{}").getOrThrow())

        assertEquals("{}", target.readText())
        assertEquals(listOf(target), target.parent.listDirectoryEntries())
    }

    @Test
    fun `a replace swaps the old contents for the new whole`() {
        val target = folder.resolve("data.yml").apply { writeText("old: true\n") }

        AtomicFiles.replace(target, "new: true\n".toByteArray()).getOrThrow()

        assertEquals("new: true\n", target.readText())
    }

    @Test
    fun `a file that cannot be written is a failure naming it, never an exception`() {
        val blocker = folder.resolve("taken").apply { writeText("a file, not a folder") }

        val result = AtomicFiles.replace(blocker.resolve("doctor.json"), "{}")

        val failure = assertInstanceOf(SculkFailure.OperationFailed::class.java, result)
        assertEquals("write doctor.json", failure.operation)
    }

    @Test
    fun `an owner-only replace makes a new file and an existing one readable by the owner alone`() {
        posix()
        val fresh = folder.resolve("fresh.key")
        val existing = folder.resolve("existing.key").apply { writeText("old") }
        Files.setPosixFilePermissions(existing, PosixFilePermissions.fromString("rw-r--r--"))

        AtomicFiles.replace(fresh, "secret", ownerOnly = true).getOrThrow()
        AtomicFiles.replace(existing, "secret", ownerOnly = true).getOrThrow()

        assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(fresh))
        assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(existing))
    }

    @Test
    fun `a plain replace keeps an existing file's permissions`() {
        posix()
        val target = folder.resolve("shared.yml").apply { writeText("old") }
        val group = PosixFilePermissions.fromString("rw-r-----")
        Files.setPosixFilePermissions(target, group)

        AtomicFiles.replace(target, "new").getOrThrow()

        assertEquals(group, Files.getPosixFilePermissions(target))
        assertEquals(listOf(target), folder.listDirectoryEntries())
    }

    @Test
    fun `two writers replacing one file at once each put their own contents there whole and leave nothing beside it`() {
        val target = folder.resolve("doctor.json").apply { writeText("old") }
        val ready = CountDownLatch(2)
        val turns = List(2) { CountDownLatch(1) }
        val writers = List(2) { index ->
            CompletableFuture.runAsync(
                {
                    DurableFiles.replace(target, "writer $index".toByteArray()) { from, to ->
                        ready.countDown()
                        turns[index].await()
                        DurableFiles.moveAtomically(from, to)
                    }
                },
                { writer -> thread { writer.run() } },
            )
        }
        assertTrue(ready.await(10, TimeUnit.SECONDS), "both writers stand just before their rename")

        for (index in turns.indices) {
            turns[index].countDown()
            writers[index].get(10, TimeUnit.SECONDS)
            assertEquals("writer $index", target.readText())
        }
        assertEquals(listOf(target), folder.listDirectoryEntries())
    }

    @Test
    fun `a writer that fails leaves the staged contents of another writer alone`() {
        val target = folder.resolve("doctor.json").apply { writeText("old") }
        DurableFiles.replace(target, "kept".toByteArray()) { from, to ->
            assertThrows(FileSystemException::class.java) {
                DurableFiles.replace(target, "lost".toByteArray()) { _, _ -> throw FileSystemException("disk full") }
            }
            DurableFiles.moveAtomically(from, to)
        }
        assertEquals("kept", target.readText())
        assertEquals(listOf(target), folder.listDirectoryEntries())
    }

    private val noRename: (Path, Path) -> Unit = { from, to -> throw AtomicMoveNotSupportedException("$from", "$to", "bind mount") }

    /** Replaces [target] on a thread of its own, where a test may interrupt it. */
    private fun replacing(target: Path, contents: String, move: (Path, Path) -> Unit): CompletableFuture<Void> = CompletableFuture.runAsync(
        { DurableFiles.replace(target, contents.toByteArray(), move = move) },
        { writer -> thread { writer.run() } },
    )

    @Test
    fun `a file no rename can replace is rewritten whole, shorter or longer than before`() {
        val target = folder.resolve("player.json").apply { writeText("a much longer profile than the next one") }
        DurableFiles.replace(target, "short".toByteArray(), move = noRename)
        assertEquals("short", target.readText())
        DurableFiles.replace(target, "longer again".toByteArray(), move = noRename)
        assertEquals("longer again", target.readText())
        assertEquals(listOf(target), folder.listDirectoryEntries())
    }

    @Test
    fun `a writer interrupted before it rewrites a file in place leaves the old contents`() {
        val target = folder.resolve("player.json").apply { writeText("old") }
        val writer = replacing(target, "new") { from, to ->
            Thread.currentThread().interrupt()
            noRename(from, to)
        }
        val failure = assertThrows(ExecutionException::class.java) { writer.get(10, TimeUnit.SECONDS) }
        assertInstanceOf(ClosedByInterruptException::class.java, failure.cause)
        assertEquals("old", target.readText())
        assertEquals(listOf(target), folder.listDirectoryEntries())
    }

    @Test
    fun `an interrupt at any moment of an in-place rewrite leaves the old contents or the new, never a part`() {
        val target = folder.resolve("player.json")
        val old = "o".repeat(200_000)
        val new = "n".repeat(300_000)
        repeat(200) { round ->
            target.writeText(old)
            val rewriting = CompletableFuture<Thread>()
            val writer = replacing(target, new) { from, to ->
                rewriting.complete(Thread.currentThread())
                noRename(from, to)
            }
            val thread = rewriting.get(10, TimeUnit.SECONDS)
            repeat(round * 20) { Thread.onSpinWait() }
            thread.interrupt()
            try {
                writer.get(10, TimeUnit.SECONDS)
                assertEquals(new, target.readText(), "round $round")
            } catch (refused: ExecutionException) {
                assertInstanceOf(ClosedByInterruptException::class.java, refused.cause)
                assertEquals(old, target.readText(), "round $round")
            }
        }
    }
}
