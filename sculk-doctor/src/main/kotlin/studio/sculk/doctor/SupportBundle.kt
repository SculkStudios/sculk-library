package studio.sculk.doctor

import studio.sculk.SculkResult
import studio.sculk.io.AtomicFiles
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.FileTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Builds one [Doctor.supportBundle] zip. Blocking; the Doctor calls it on an async thread. */
internal class SupportBundle(private val report: DoctorReport, private val dataFolder: Path, private val redact: Redactor) {
    private val entries = LinkedHashMap<String, String>()
    private val notes = ArrayList<String>()

    fun write(files: List<Path>, extras: Map<String, String>, live: List<String>): SculkResult<Path> {
        val masked = DoctorReport(
            report.plugin,
            report.server,
            report.sculkVersion,
            report.findings.map(redact::finding),
            report.checks,
            report.createdAt,
        )
        entries["doctor.txt"] = masked.toText()
        entries["doctor.json"] = masked.toJson()
        entries["live.txt"] = redact.text(live.joinToString("\n", postfix = "\n"))
        files.forEach(::add)
        extras.forEach { (name, text) -> entries[name] = redact.file(name, text) }
        entries["bundle.txt"] = manifest()
        return AtomicFiles.replace(target(), zip(), ownerOnly = true)
    }

    private fun add(file: Path) {
        val name = unique("files/" + nameOf(file))
        try {
            if (Files.isDirectory(file)) {
                notes += "not included: $file (a folder; name its files)"
                return
            }
            val size = Files.size(file)
            val text = decode(tail(file, size), cut = size > Doctor.MAX_FILE_BYTES)
            entries[name] = redact.file(file.fileName.toString(), text)
            if (size > Doctor.MAX_FILE_BYTES) notes += "$name holds the last ${Doctor.MAX_FILE_BYTES} of its $size bytes"
        } catch (_: NoSuchFileException) {
            notes += "not included: $file (no such file)"
        } catch (failure: IOException) {
            notes += "not included: $file (${failure.javaClass.simpleName}: ${redact.text(failure.message.orEmpty())})"
        }
    }

    /**
     * The text of a file, whose beginning is missing when it was [cut]. The rest of a line, and of a private key, is
     * dropped with it: nothing would show that it belongs to a secret.
     */
    private fun decode(bytes: ByteArray, cut: Boolean): String {
        val text = String(bytes, if (isUtf16(bytes)) Charsets.UTF_16 else Charsets.UTF_8)
        if (!cut) return text
        val lines = text.substring(text.indexOf('\n') + 1)
        val marker = KEY_MARKER.find(lines) ?: return lines
        return if (marker.groupValues[1] == "END") lines.substring(marker.range.last + 1).trimStart() else lines
    }

    /** The end of a larger file, behind the byte order mark that says how to read it. */
    private fun tail(file: Path, size: Long): ByteArray {
        if (size <= Doctor.MAX_FILE_BYTES) return Files.readAllBytes(file)
        Files.newByteChannel(file, StandardOpenOption.READ).use { channel ->
            val buffer = ByteBuffer.allocate(MARK_BYTES + Doctor.MAX_FILE_BYTES).limit(MARK_BYTES)
            channel.read(buffer)
            if (!isUtf16(buffer.array())) buffer.position(0)
            channel.position(size - Doctor.MAX_FILE_BYTES)
            buffer.limit(buffer.position() + Doctor.MAX_FILE_BYTES)
            while (buffer.hasRemaining()) {
                if (channel.read(buffer) < 0) break
            }
            return buffer.array().copyOf(buffer.position())
        }
    }

    private fun isUtf16(bytes: ByteArray): Boolean = bytes.size >= MARK_BYTES &&
        ((bytes[0] == LOW && bytes[1] == HIGH) || (bytes[0] == HIGH && bytes[1] == LOW))

    // Inside the data folder a file keeps its relative path, so two plugins' config.yml stay apart.
    private fun nameOf(file: Path): String {
        val absolute = file.toAbsolutePath().normalize()
        val folder = dataFolder.toAbsolutePath().normalize()
        val relative = if (absolute.startsWith(folder) && absolute != folder) folder.relativize(absolute) else absolute.fileName
        return relative.joinToString("/")
    }

    private fun unique(name: String): String {
        if (name !in entries) return name
        val dot = name.lastIndexOf('.').takeIf { it > name.lastIndexOf('/') } ?: name.length
        return generateSequence(2) { it + 1 }.map { "${name.substring(0, dot)}-$it${name.substring(dot)}" }.first { it !in entries }
    }

    private fun manifest(): String = buildString {
        append("Support bundle for ${report.plugin} on ${report.server}, Sculk ${report.sculkVersion}, ${report.createdAt}\n")
        append("Credentials were masked before it was written; read it before you share it.\n\n")
        (entries.keys + "bundle.txt").forEach { append(it).append('\n') }
        if (notes.isNotEmpty()) append('\n')
        notes.forEach { append(it).append('\n') }
    }

    private fun zip(): ByteArray {
        val bytes = ByteArrayOutputStream()
        val time = FileTime.from(report.createdAt)
        ZipOutputStream(bytes).use { zip ->
            entries.forEach { (name, text) ->
                zip.putNextEntry(ZipEntry(name).apply { lastModifiedTime = time })
                zip.write(text.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    private fun target(): Path {
        val folder = dataFolder.resolve(FOLDER)
        val stamp = STAMP.format(report.createdAt.atOffset(ZoneOffset.UTC))
        return generateSequence(1) { it + 1 }
            .map { folder.resolve(if (it == 1) "support-$stamp.zip" else "support-$stamp-$it.zip") }
            .first { Files.notExists(it) }
    }

    companion object {
        const val FOLDER = "support"
        private const val MARK_BYTES = 2
        private const val LOW = 0xFF.toByte()
        private const val HIGH = 0xFE.toByte()
        private val KEY_MARKER = Regex("-----(BEGIN|END) [A-Z0-9 ]{0,40}PRIVATE KEY(?: BLOCK)?-----")
        private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
    }
}
