package studio.sculk.config

import studio.sculk.SculkHandle
import java.io.IOException
import java.nio.file.ClosedWatchServiceException
import java.nio.file.Path
import java.nio.file.StandardWatchEventKinds
import java.nio.file.WatchKey
import java.nio.file.WatchService
import java.util.concurrent.TimeUnit
import kotlin.io.path.name

/**
 * Watches one file's directory and runs [onChange] on its own virtual thread [debounceMillis] after
 * the last event of a burst. An overflowed event queue counts as a change.
 */
internal class ConfigWatcher private constructor(
    private val path: Path,
    private val service: WatchService,
    debounceMillis: Long,
    private val onChange: () -> Unit,
) : SculkHandle {
    private val debounceNanos = TimeUnit.MILLISECONDS.toNanos(debounceMillis)

    // One thread waits for events and for the end of a burst, so a reload never overlaps the next wait.
    private fun poll() {
        var due = NOT_DUE
        while (true) {
            val key = try {
                if (due == NOT_DUE) service.take() else service.poll(maxOf(0, due - System.nanoTime()), TimeUnit.NANOSECONDS)
            } catch (_: ClosedWatchServiceException) {
                return
            } catch (_: InterruptedException) {
                return
            }
            if (key == null) {
                due = NOT_DUE
                onChange()
            } else if (concernsFile(key)) {
                due = System.nanoTime() + debounceNanos
            }
        }
    }

    private fun concernsFile(key: WatchKey): Boolean {
        val changed = key.pollEvents().any {
            it.kind() == StandardWatchEventKinds.OVERFLOW || (it.context() as? Path)?.name == path.name
        }
        key.reset()
        return changed
    }

    override fun close() {
        service.close()
    }

    companion object {
        private const val NOT_DUE = Long.MIN_VALUE

        fun start(path: Path, debounceMillis: Long, onChange: () -> Unit): ConfigWatcher {
            val directory = path.toAbsolutePath().parent
            val service = directory.fileSystem.newWatchService()
            try {
                directory.register(service, StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_MODIFY)
            } catch (failure: IOException) {
                service.close()
                throw failure
            }
            val watcher = ConfigWatcher(path, service, debounceMillis, onChange)
            Thread.ofVirtual().name("sculk-config-watch-${path.name}").start(watcher::poll)
            return watcher
        }
    }
}
