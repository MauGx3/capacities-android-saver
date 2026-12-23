package dev.sharetocapacities.core

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
enum class Status {
    PENDING,
    SAVED,
    FAILED,

    /** Shared again after it was saved; waits for "Save again". */
    DUPLICATE,
}

/** What is about to be sent. Kept until it arrives, so that a retry sends the same thing. */
@Serializable
data class Draft(
    val title: String,
    val description: String?,
    val markdown: String,
    val reader: Reader,
    /** A plain link only because the page could not be reached at the time. */
    val pageUnreachable: Boolean = false,
)

@Serializable
data class SaveRecord(
    val id: String,
    val url: String,
    val createdAt: Long,
    val status: Status = Status.PENDING,
    /** True while Firecrawl text is being added to an already saved link-only object. */
    val appending: Boolean = false,
    val idempotencyKey: String = UUID.randomUUID().toString(),
    /** When the current write was first sent to Capacities. */
    val firstSentAt: Long? = null,
    val draft: Draft? = null,
    val downloadFailures: Int = 0,
    val title: String? = null,
    val reader: Reader? = null,
    val objectId: String? = null,
    val spaceId: String? = null,
    val error: String? = null,
    /** The last attempt failed because of the Capacities token. */
    val needsToken: Boolean = false,
) {
    val linkOnly: Boolean get() = status == Status.SAVED && reader == Reader.NONE
}

/** What the list shows: every unfinished save and the newest finished ones. */
fun List<SaveRecord>.forDisplay(finished: Int = 50): List<SaveRecord> {
    var shown = 0
    return filter { it.status == Status.PENDING || it.status == Status.FAILED || ++shown <= finished }
}

sealed interface Intake {
    val record: SaveRecord

    data class Queued(override val record: SaveRecord) : Intake
    data class AlreadySaved(override val record: SaveRecord) : Intake
}

/**
 * The saves, newest first, in one JSON file. Every change is on disk before the call returns.
 * Use one instance per file.
 */
class SaveStore(private val file: File, private val now: () -> Long = System::currentTimeMillis) {
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(SaveRecord.serializer())
    private val state = MutableStateFlow(load())

    val records: StateFlow<List<SaveRecord>> get() = state

    fun get(id: String): SaveRecord? = state.value.firstOrNull { it.id == id }

    @Synchronized
    fun update(id: String, change: (SaveRecord) -> SaveRecord): SaveRecord? {
        val updated = change(get(id) ?: return null)
        write(state.value.map { if (it.id == id) updated else it })
        return updated
    }

    /** Records a shared URL. An unfinished save of the same URL is reused. */
    @Synchronized
    fun intake(url: String): Intake {
        val same = state.value.filter { it.url == url }
        same.firstOrNull { (it.status == Status.PENDING || it.status == Status.FAILED) && !it.appending }
            ?.let { old ->
                val record = update(old.id) { it.copy(status = Status.PENDING, error = null, needsToken = false, downloadFailures = 0) }
                return Intake.Queued(record!!)
            }
        val saved = same.any { it.status == Status.SAVED || it.appending }
        if (saved) same.firstOrNull { it.status == Status.DUPLICATE }?.let { return Intake.AlreadySaved(it) }
        val record = SaveRecord(
            id = UUID.randomUUID().toString(),
            url = url,
            createdAt = now(),
            status = if (saved) Status.DUPLICATE else Status.PENDING,
        )
        write(trim(listOf(record) + state.value))
        return if (saved) Intake.AlreadySaved(record) else Intake.Queued(record)
    }

    fun saveAgain(id: String): Boolean = move(id, { it.status == Status.DUPLICATE }) {
        it.copy(status = Status.PENDING)
    }

    fun retry(id: String): Boolean = move(id, { it.status == Status.FAILED }) {
        it.copy(status = Status.PENDING, error = null, needsToken = false, downloadFailures = 0)
    }

    fun retryWithFirecrawl(id: String): Boolean = move(id, { it.linkOnly && it.objectId != null }) {
        // An append that may have arrived is repeated as it was, under the same key.
        val kept = it.draft != null
        it.copy(
            status = Status.PENDING,
            appending = true,
            idempotencyKey = if (kept) it.idempotencyKey else UUID.randomUUID().toString(),
            firstSentAt = it.firstSentAt.takeIf { kept },
            error = null,
            needsToken = false,
        )
    }

    /** Queues the saves that failed because of the token. Returns their ids. */
    @Synchronized
    fun requeueTokenFailures(): List<String> =
        state.value.filter { it.needsToken }.map { it.id }.filter { id ->
            retry(id) || retryWithFirecrawl(id)
        }

    @Synchronized
    private fun move(id: String, allowed: (SaveRecord) -> Boolean, change: (SaveRecord) -> SaveRecord): Boolean {
        val record = get(id)?.takeIf(allowed) ?: return false
        update(record.id, change)
        return true
    }

    // Old finished saves are dropped. Unfinished ones are always kept.
    private fun trim(records: List<SaveRecord>): List<SaveRecord> {
        var finished = 0
        return records.filter { it.status == Status.PENDING || it.status == Status.FAILED || ++finished <= MAX_FINISHED }
    }

    private fun load(): List<SaveRecord> {
        if (!file.exists()) return emptyList()
        return try {
            json.decodeFromString(serializer, file.readText())
        } catch (e: IllegalArgumentException) {
            // Keep the unreadable file instead of overwriting it.
            file.renameTo(File(file.path + ".unreadable-" + now()))
            emptyList()
        }
    }

    private fun write(records: List<SaveRecord>) {
        file.absoluteFile.parentFile?.mkdirs()
        val temporary = File(file.path + ".tmp")
        FileOutputStream(temporary).use {
            it.write(json.encodeToString(serializer, records).toByteArray())
            it.fd.sync()
        }
        Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        state.value = records
    }

    private companion object {
        const val MAX_FINISHED = 500
    }
}
