package studio.sculk.licensing

import kotlinx.coroutines.delay
import studio.sculk.io.DurableFiles
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.Base64

internal class StoredLease(val bytes: ByteArray, val received: Long, val iat: Long)

internal data class LicenseState(
    val highWater: Long = Long.MIN_VALUE,
    val revoked: Set<String> = emptySet(),
    val refused: String? = null,
    val unknownRefusal: Boolean = false,
    val refusedKey: String? = null,
    val leaseNonce: String? = null,
    val answerIat: Long = Long.MIN_VALUE,
    val removedInstall: String? = null,
    val retiredKey: String? = null,
    val disclosed: Boolean = false,
    val noticeHashes: Set<String> = emptySet(),
) {
    fun interruptedAcceptance(claims: Claims): Boolean = claims.nonce != leaseNonce && claims.iat >= answerIat

    fun accepted(received: Long, claims: Claims): LicenseState = LicenseState(
        received,
        revoked,
        leaseNonce = claims.nonce,
        answerIat = claims.iat,
        disclosed = disclosed,
        noticeHashes = noticeHashes,
    )
}

internal class StoredDecision(val result: OfflineLease, val lease: StoredLease? = null, val answer: Opened.Verified? = null)

/** Per-handle state. Access is serialized with the request that produced each answer. */
internal class LeaseStore(folder: Path, private val write: (Path, ByteArray?) -> Unit = ::replaceFile) {
    private val lockFile = folder.resolve(".license.lock")
    private val installFile = folder.resolve("license.install")
    private val leaseFile = folder.resolve("license.lease")
    private val stateFile = folder.resolve("license.state")
    var state = LicenseState()
        private set
    var writeFailed = false
        private set
    private val unreadable = mutableSetOf<Path>()
    private val records = mutableMapOf<Path, Map<String, String>>()
    val readProblem: String get() {
        val files = unreadable.joinToString(" and ") { it.fileName.toString() }
        return "Could not read $files. Check file permissions and close any program using these files, then restart the server."
    }
    val readFailed: Boolean get() = unreadable.isNotEmpty()
    private var runningNonce: String? = null
    var hadLease = false
        private set

    private fun installId(): String? = try {
        read(installFile)?.get("id")?.takeIf { Envelope.decode(it)?.size == 16 }
    } catch (_: Exception) {
        null
    }

    private fun receiptOrNull(): StoredLease? = try {
        readLease()
    } catch (_: Exception) {
        null
    }

    suspend fun begin(nowMillis: Long, product: LicenseProduct): String? {
        state = readState()
        var previous = installId()
        var receipt = receiptOrNull()
        if (readFailed) {
            // Another program may briefly have the file open. Retry before choosing an identity.
            delay(25)
            state = readState()
            previous = installId()
            receipt = receiptOrNull()
        }
        remember(product.revokedKids)
        hadLease = receipt != null || leaseFile in unreadable
        if (previous != null && previous != state.removedInstall) return previous
        val recovered = receipt?.let { recoverInstall(it, product, nowMillis / 1000) }
        val id = recovered ?: newId()
        if (installFile in unreadable) return recovered
        return coordinated {
            // A concurrent startup may already have created the install while we were recovering.
            installId()?.takeUnless { it == state.removedInstall }
                ?: id.takeIf { save(installFile, "id=$id\ncreated=$nowMillis\n") }
        } ?: recovered
    }

    private fun recoverInstall(receipt: StoredLease, product: LicenseProduct, now: Long): String? {
        val opened = Envelope.open(receipt.bytes, product.context(state.revoked, now))
        remember(opened.revokedKids)
        if (opened !is Opened.Verified) return null
        val lease = opened.payload as? Payload.Lease ?: return null
        val claims = opened.claims
        if (claims.product != product.id || receipt.iat != claims.iat || !lease.withinCaps(claims.iat)) return null
        return claims.installId.takeIf { it != state.removedInstall && Envelope.decode(it)?.size == 16 }
    }

    fun disclosed() {
        persist(state.copy(disclosed = true))
    }

    fun newNotices(notices: List<String>): List<String> {
        val seen = state.noticeHashes.toMutableSet()
        val fresh = notices.filter { text ->
            val digest = MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray())
            seen.add(Base64.getUrlEncoder().withoutPadding().encodeToString(digest))
        }
        if (fresh.isNotEmpty()) persist(state.copy(noticeHashes = seen.toList().takeLast(16384).toSet()))
        return fresh
    }

    fun remember(kids: Set<String>) {
        if (!state.revoked.containsAll(kids)) persist(state.copy(revoked = state.revoked + kids))
    }

    // Only the lease file commits an acceptance. Never clear an old refusal on disk if the new receipt did not land.
    fun accept(bytes: ByteArray, received: Long, answer: Opened.Verified): Boolean = coordinated {
        val claims = answer.claims
        val current = installId()
        if (current != null && current != claims.installId) {
            writeFailed = true
            return@coordinated false
        }
        if (leaseFile in unreadable) receiptOrNull()
        runningNonce = claims.nonce
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        if (!save(leaseFile, "lease_received=$received\nlease_iat=${claims.iat}\nenvelope=$encoded\n")) {
            remember(answer.revokedKids)
            return@coordinated false
        }
        hadLease = true
        persist(state.accepted(received, claims).copy(revoked = answer.revokedKids))
        true
    } ?: false

    // Record the nonce of the actual file, even if a previous renewal failed to write its state.
    fun refuse(answer: Opened.Verified, code: LicenseCode, removed: Boolean, context: VerificationContext, alsoRefused: String? = null) {
        coordinated {
            val claims = answer.claims
            val current = installId()
            val previous = receiptOrNull()?.let {
                val opened = Envelope.open(it.bytes, context)
                (opened as? Opened.Verified)?.claims
            }
            // A delayed answer for a former installation must not change the current owner's state.
            if (current != null && current != claims.installId) return@coordinated
            if (previous != null && (previous.installId != claims.installId || previous.product != claims.product)) return@coordinated
            // Retire a different receipt only when its own key also received a verified refusal.
            // A later acceptance of that key may have committed its receipt but failed to update the state.
            val retired = previous?.takeUnless(state::interruptedAcceptance)?.keyFp
                ?.takeIf { it == state.refusedKey || it == state.retiredKey } ?: alsoRefused
            persist(
                state.copy(
                    revoked = answer.revokedKids,
                    refused = (answer.payload as? Payload.Refusal)?.lk ?: code.lk,
                    unknownRefusal = code == LicenseCode.UNKNOWN_REFUSAL,
                    refusedKey = claims.keyFp,
                    retiredKey = retired,
                    leaseNonce = previous?.nonce ?: runningNonce ?: state.leaseNonce ?: "unknown",
                    answerIat = claims.iat,
                    removedInstall = claims.installId.takeIf { removed },
                ),
            )
            // If writing state failed, still try to retire the obsolete lease.
            if (previous != null && (previous.keyFp == claims.keyFp || previous.keyFp == alsoRefused)) save(leaseFile, null)
            if (removed && current == claims.installId) save(installFile, null)
        }
    }

    // Lock a stable sibling, since replacing one of the data files changes its identity.
    // No lock is held across a request, coroutine suspension or a wait on another server.
    private fun <T> coordinated(action: () -> T): T? {
        try {
            Files.createDirectories(lockFile.toAbsolutePath().parent)
            FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS).use { channel ->
                val lock = channel.tryLock()
                if (lock != null) return lock.use { action() }
            }
        } catch (_: OverlappingFileLockException) {
            // Another handle in this JVM is updating the same folder.
        } catch (_: IOException) {
            // A read-only folder can still supply a saved licence.
        } catch (_: SecurityException) {
            // File access is restricted by the host.
        } catch (_: UnsupportedOperationException) {
            // The file system cannot coordinate updates.
        }
        writeFailed = true
        return null
    }

    fun offline(binding: Binding, context: VerificationContext): StoredDecision {
        fun deny(lk: String) = StoredDecision(OfflineLease.Denied(lk, state.revoked))
        val stored = try {
            readLease() ?: return deny("LK-05")
        } catch (_: Exception) {
            return deny("LK-08")
        }
        val answer = Envelope.open(stored.bytes, context)
        remember(answer.revokedKids)
        if (answer !is Opened.Verified) return deny("LK-08")
        val claims = answer.claims
        val lease = answer.payload as? Payload.Lease ?: return deny("LK-08")
        if (!lease.withinCaps(claims.iat)) return deny("LK-08")
        if (!claims.matches(binding) || !lease.covers(binding.major)) return deny("LK-07")
        if (claims.iat != stored.iat) return deny("LK-08")

        // A crash after replacing the receipt leaves the old nonce in state. An older backup cannot undo a refusal.
        if (state.interruptedAcceptance(claims)) {
            persist(state.accepted(stored.received, claims))
        }
        if (state.refusedKey == binding.keyFp || state.retiredKey == binding.keyFp) return deny("LK-05")
        val receipt = Receipt(stored.received, stored.iat, state.highWater)
        val result = OfflineLease.decide(answer, receipt, binding, context)
        if (result is OfflineLease.Allowed) {
            runningNonce = claims.nonce
            if (result.highWater != state.highWater) persist(state.copy(highWater = result.highWater))
        }
        return StoredDecision(result, stored, answer)
    }

    private fun persist(next: LicenseState) {
        state = next
        save(
            stateFile,
            "high_water=${next.highWater}\nrevoked_kids=${next.revoked.sorted().joinToString(",")}\n" +
                "refused=${next.refused.orEmpty()}\nrefused_key=${next.refusedKey.orEmpty()}\n" +
                "unknown_refusal=${next.unknownRefusal}\n" +
                "lease_nonce=${next.leaseNonce.orEmpty()}\nanswer_iat=${next.answerIat}\n" +
                "removed_install=${next.removedInstall.orEmpty()}\nretired_key=${next.retiredKey.orEmpty()}\n" +
                "disclosed=${next.disclosed}\nnotices=${next.noticeHashes.joinToString(",")}\n",
        )
    }

    private fun readState(): LicenseState = try {
        val map = read(stateFile).orEmpty()
        LicenseState(
            map["high_water"]?.toLongOrNull() ?: Long.MIN_VALUE,
            map["revoked_kids"].orEmpty().split(',').filter { Regex("(prod|test)-[a-z0-9-]{1,48}").matches(it) }.toSet(),
            map["refused"]?.takeIf { Regex("LK-[0-9]{2}").matches(it) },
            map["unknown_refusal"] == "true",
            map["refused_key"]?.takeIf { Regex("[a-f0-9]{12}").matches(it) },
            map["lease_nonce"]?.takeIf { it == "unknown" || Envelope.decode(it)?.size == 16 },
            map["answer_iat"]?.toLongOrNull() ?: Long.MIN_VALUE,
            map["removed_install"]?.takeIf { Envelope.decode(it)?.size == 16 },
            map["retired_key"]?.takeIf { Regex("[a-f0-9]{12}").matches(it) },
            map["disclosed"] == "true",
            map["notices"].orEmpty().split(',').filter { it.length == 43 && Envelope.decode(it)?.size == 32 }.toSet(),
        )
    } catch (_: Exception) {
        LicenseState()
    }

    private fun readLease(): StoredLease? {
        val map = read(leaseFile) ?: return null
        return StoredLease(
            requireNotNull(Envelope.decode(map.getValue("envelope"))),
            map.getValue("lease_received").toLong(),
            map.getValue("lease_iat").toLong(),
        )
    }

    private fun read(path: Path): Map<String, String>? {
        val limit = if (path == stateFile) 1024 * 1024 else 65536
        val bytes = try {
            Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { it.readNBytes(limit + 1) }
        } catch (_: NoSuchFileException) {
            unreadable.remove(path)
            records.remove(path)
            return null
        } catch (failure: IOException) {
            unreadable.add(path)
            throw failure
        } catch (failure: SecurityException) {
            unreadable.add(path)
            throw failure
        }
        unreadable.remove(path)
        records.remove(path)
        require(bytes.size <= limit)
        val fields = mutableMapOf<String, String>()
        bytes.decodeToString(throwOnInvalidSequence = true).lineSequence().filter(String::isNotEmpty).forEach {
            require('=' in it && fields.put(it.substringBefore('='), it.substringAfter('=')) == null)
        }
        require(fields["format"] == "1")
        records[path] = fields
        return fields
    }

    fun resetWriteFailure() {
        writeFailed = false
    }

    private fun save(path: Path, text: String?): Boolean {
        if (path in unreadable && (path != leaseFile || text == null)) return false
        return try {
            val bytes = text?.let {
                val keys = it.lineSequence().map { line -> line.substringBefore('=') }.toSet()
                buildString {
                    append("format=1\n").append(it)
                    for ((name, value) in records[path].orEmpty()) {
                        if (name != "format" && name !in keys) append("$name=$value\n")
                    }
                }.encodeToByteArray()
            }
            write(path, bytes)
            unreadable.remove(path)
            if (text == null) records.remove(path)
            true
        } catch (_: Exception) {
            writeFailed = true
            false
        }
    }
}

internal fun replaceFile(path: Path, bytes: ByteArray?) {
    if (bytes == null) {
        Files.deleteIfExists(path)
        return
    }
    DurableFiles.replace(path, bytes, DurableFiles.OWNER_ONLY) { from, to ->
        try {
            DurableFiles.moveAtomically(from, to)
        } catch (failure: FileSystemException) {
            // A receipt must never fall back to an in-place write on a single-file bind mount.
            throw IOException("Cannot replace licence file atomically.", failure)
        }
    }
}
