package dev.sharetocapacities.core

import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

/** Reads page text out of downloaded HTML. On the phone this is Defuddle in a WebView. */
fun interface PhoneReader {
    suspend fun read(html: String, url: String): PageContent?
}

data class Config(
    val capacitiesToken: String?,
    val firecrawlKey: String?,
    /** "Use Firecrawl when the phone cannot read a page". */
    val firecrawlFallback: Boolean,
    val spaceId: String?,
)

sealed interface Outcome {
    /** Saved, or Firecrawl text was added or could not be found. */
    data class Saved(val record: SaveRecord) : Outcome
    data class Failed(val record: SaveRecord) : Outcome

    /** Try again later, after at least [waitSeconds]. */
    data class Retry(val waitSeconds: Long = 0) : Outcome
    data object Nothing : Outcome
}

/** Carries one pending save as far as it can go. */
class SaveProcessor(
    private val store: SaveStore,
    private val downloader: Downloader,
    private val phoneReader: PhoneReader,
    private val config: () -> Config,
    private val rememberSpaceId: (String) -> Unit,
    private val capacitiesUrl: HttpUrl = "https://api.capacities.io".toHttpUrl(),
    private val firecrawlUrl: HttpUrl = "https://api.firecrawl.dev".toHttpUrl(),
    private val now: () -> Long = System::currentTimeMillis,
) {
    suspend fun process(id: String): Outcome {
        val record = store.get(id)?.takeIf { it.status == Status.PENDING } ?: return Outcome.Nothing
        val settings = config()
        val token = settings.capacitiesToken
        if (token == null || !isValidKey(token)) return fail(record, "Add your Capacities token in the app, then retry.")
        val capacities = Capacities(token, capacitiesUrl)
        return try {
            if (record.appending) append(record, settings, capacities) else create(record, settings, capacities)
        } catch (e: CapacitiesError.RateLimited) {
            Outcome.Retry(e.resetSeconds)
        } catch (e: CapacitiesError.Temporary) {
            Outcome.Retry()
        } catch (e: CapacitiesError) {
            fail(record, e.message.orEmpty())
        }
    }

    private suspend fun create(record: SaveRecord, settings: Config, capacities: Capacities): Outcome {
        val spaceId = settings.spaceId ?: capacities.space().id.also(rememberSpaceId)
        var current = record

        // The idempotency key only holds for 24 hours. After that, look for the object first.
        if (isStale(current)) {
            val existing = find(capacities, current)
            if (existing != null) return saved(current, existing, spaceId, current.draft?.reader)
            current = change(current) { it.copy(idempotencyKey = newKey(), firstSentAt = null) }
        }

        val draft = current.draft ?: run {
            val draft = read(current, settings) ?: return Outcome.Retry()
            current = change(current) { it.copy(draft = draft, title = draft.title) }
            draft
        }
        current = change(current) { it.copy(firstSentAt = it.firstSentAt ?: now()) }

        val objectId = try {
            capacities.createWeblink(current.url, draft.title, draft.description, draft.markdown, current.idempotencyKey)
        } catch (e: CapacitiesError.Invalid) {
            if (draft.reader == Reader.NONE) throw e
            // The page text was refused: keep the link.
            change(current) {
                it.copy(
                    draft = Draft(Notes.title(null, it.url), null, Notes.LINK_ONLY, Reader.NONE),
                    idempotencyKey = newKey(),
                    firstSentAt = null,
                )
            }
            return Outcome.Retry()
        }
        return saved(current, objectId, spaceId, draft.reader)
    }

    /** Null means the page is unreachable for now and worth another try. */
    private suspend fun read(record: SaveRecord, settings: Config): Draft? {
        val download = downloader.get(record.url)
        if (download is Download.Unavailable && record.downloadFailures < MAX_DOWNLOAD_RETRIES) {
            change(record) { it.copy(downloadFailures = it.downloadFailures + 1) }
            return null
        }
        val phone = (download as? Download.Page)?.let { readOnPhone(it) }
        val firecrawl = if (settings.firecrawlFallback && Notes.isThin(phone)) {
            firecrawl(settings)?.scrape(record.url)
        } else {
            null
        }
        val (page, reader) = Notes.choose(phone, firecrawl)
        return Draft(Notes.title(page, record.url), Notes.description(page), Notes.body(page), reader)
    }

    // A page that breaks the reader is still saved, as a link.
    private suspend fun readOnPhone(page: Download.Page): PageContent? =
        try {
            phoneReader.read(page.html, page.finalUrl)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

    private suspend fun append(record: SaveRecord, settings: Config, capacities: Capacities): Outcome {
        var current = record
        val objectId = checkNotNull(current.objectId)
        if (isStale(current)) {
            val existing = capacities.getObject(objectId)
            if (capacities.notesContain(existing, Notes.FIRECRAWL_HEADING)) {
                return saved(current, objectId, current.spaceId, Reader.FIRECRAWL)
            }
            current = change(current) { it.copy(idempotencyKey = newKey(), firstSentAt = null) }
        }
        val draft = current.draft ?: run {
            val firecrawl = firecrawl(settings) ?: return keepLink(current, "Add a Firecrawl key in the app first.")
            val page = firecrawl.scrape(current.url)
                ?: return keepLink(current, "Firecrawl could not read this page.")
            val markdown = Notes.limit(Notes.FIRECRAWL_HEADING + "\n\n" + Notes.body(page))
            val draft = Draft(current.title.orEmpty(), null, markdown, Reader.FIRECRAWL)
            current = change(current) { it.copy(draft = draft) }
            draft
        }
        current = change(current) { it.copy(firstSentAt = it.firstSentAt ?: now()) }
        capacities.appendNotes(objectId, draft.markdown, current.idempotencyKey)
        return saved(current, objectId, current.spaceId, Reader.FIRECRAWL)
    }

    private suspend fun find(capacities: Capacities, record: SaveRecord): String? {
        val title = record.draft?.title ?: return null
        return capacities.searchWeblinks(title).firstOrNull { id ->
            val found = try {
                capacities.weblinkUrl(capacities.getObject(id))
            } catch (e: CapacitiesError.NotFound) {
                null
            }
            found != null && Urls.normalize(found) == record.url
        }
    }

    private fun firecrawl(settings: Config): Firecrawl? =
        settings.firecrawlKey?.takeIf(::isValidKey)?.let { Firecrawl(it, firecrawlUrl) }

    private fun isStale(record: SaveRecord): Boolean =
        record.firstSentAt?.let { now() - it >= KEY_LIFETIME_MS } == true

    private fun newKey() = UUID.randomUUID().toString()

    private fun change(record: SaveRecord, change: (SaveRecord) -> SaveRecord): SaveRecord =
        store.update(record.id, change) ?: change(record)

    private fun saved(record: SaveRecord, objectId: String, spaceId: String?, reader: Reader?): Outcome =
        Outcome.Saved(
            change(record) {
                it.copy(
                    status = Status.SAVED,
                    appending = false,
                    objectId = objectId,
                    spaceId = spaceId,
                    reader = reader,
                    draft = null,
                    firstSentAt = null,
                    error = null,
                )
            },
        )

    /** A failed Firecrawl retry leaves the saved link as it was. */
    private fun keepLink(record: SaveRecord, message: String): Outcome =
        Outcome.Failed(
            change(record) {
                it.copy(status = Status.SAVED, appending = false, draft = null, firstSentAt = null, error = message)
            },
        )

    private fun fail(record: SaveRecord, message: String): Outcome =
        if (record.appending) {
            keepLink(record, message)
        } else {
            Outcome.Failed(change(record) { it.copy(status = Status.FAILED, error = message) })
        }

    private companion object {
        const val MAX_DOWNLOAD_RETRIES = 2
        const val KEY_LIFETIME_MS = 23L * 60 * 60 * 1000
    }
}
