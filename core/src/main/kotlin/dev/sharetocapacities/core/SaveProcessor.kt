package dev.sharetocapacities.core

import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import okhttp3.Dns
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
    private val dns: Dns = Dns.SYSTEM,
) {
    suspend fun process(id: String): Outcome {
        val record = store.get(id)?.takeIf { it.status == Status.PENDING } ?: return Outcome.Nothing
        val settings = config()
        val token = settings.capacitiesToken
        if (token == null || !isValidKey(token)) {
            return fail(record, "Add your Capacities token in the app, then retry.", needsToken = true)
        }
        val capacities = Capacities(token, capacitiesUrl)
        return try {
            if (record.appending) append(record, settings, capacities) else create(record, settings, capacities)
        } catch (e: CapacitiesError.RateLimited) {
            Outcome.Retry(e.resetSeconds)
        } catch (e: CapacitiesError.Temporary) {
            Outcome.Retry()
        } catch (e: CapacitiesError) {
            val needsToken = e is CapacitiesError.Unauthorized || e is CapacitiesError.NoWriteAccess
            // Content that was refused is not worth sending again.
            fail(record, e.message.orEmpty(), needsToken, keepDraft = e !is CapacitiesError.Invalid)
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
        } catch (e: CapacitiesError) {
            // Neither the page nor Capacities could be reached: read the page again next time.
            // The key stays, so a write that did arrive is not repeated.
            if (draft.pageUnreachable && draft.reader == Reader.NONE) {
                change(current) { it.copy(draft = null, downloadFailures = 0) }
            }
            throw e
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
        val firecrawl = if (settings.firecrawlFallback && download != Download.Gone && Notes.isThin(phone)) {
            firecrawl(settings)?.scrape(record.url)
        } else {
            null
        }
        val (page, reader) = Notes.choose(phone, firecrawl)
        return Draft(
            Notes.title(page, record.url),
            Notes.description(page),
            Notes.body(page),
            reader,
            pageUnreachable = download == Download.Unavailable,
        )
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

    // GET /object allows 30 calls a minute, so only exact title matches are read, and not all.
    private suspend fun find(capacities: Capacities, record: SaveRecord): String? {
        // A dropped draft was a plain link, whose title comes from the URL.
        val titles = listOfNotNull(record.draft?.title, Notes.title(null, record.url)).distinct()
        var reads = 0
        for (title in titles) {
            for (match in capacities.searchWeblinks(title).filter { it.title.trim() == title }) {
                if (reads++ >= MAX_DUPLICATE_READS) return null
                val found = try {
                    capacities.weblinkUrl(capacities.getObject(match.id))
                } catch (e: CapacitiesError.NotFound) {
                    null
                }
                if (found != null && Urls.normalize(found) == record.url) return match.id
            }
        }
        return null
    }

    private fun firecrawl(settings: Config): Firecrawl? =
        settings.firecrawlKey?.takeIf(::isValidKey)?.let { Firecrawl(it, firecrawlUrl, dns = dns) }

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
                    needsToken = false,
                )
            },
        )

    /**
     * A failed Firecrawl retry leaves the saved link as it was. Text already fetched is kept with
     * its key, so that asking again neither pays twice nor appends twice.
     */
    private fun keepLink(
        record: SaveRecord,
        message: String,
        needsToken: Boolean = false,
        keepDraft: Boolean = true,
    ): Outcome =
        Outcome.Failed(
            change(record) {
                it.copy(
                    status = Status.SAVED,
                    appending = false,
                    draft = it.draft.takeIf { keepDraft },
                    firstSentAt = it.firstSentAt.takeIf { keepDraft },
                    error = message,
                    needsToken = needsToken,
                )
            },
        )

    private fun fail(
        record: SaveRecord,
        message: String,
        needsToken: Boolean = false,
        keepDraft: Boolean = true,
    ): Outcome =
        if (record.appending) {
            keepLink(record, message, needsToken, keepDraft)
        } else {
            Outcome.Failed(
                change(record) { it.copy(status = Status.FAILED, error = message, needsToken = needsToken) },
            )
        }

    private companion object {
        const val MAX_DOWNLOAD_RETRIES = 2
        const val MAX_DUPLICATE_READS = 20
        const val KEY_LIFETIME_MS = 23L * 60 * 60 * 1000
    }
}
