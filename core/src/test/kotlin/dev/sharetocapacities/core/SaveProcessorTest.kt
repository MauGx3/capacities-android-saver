package dev.sharetocapacities.core

import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** One server plays the web page, Capacities and Firecrawl. */
class SaveProcessorTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val server = MockWebServer()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val replies = mutableMapOf<String, ArrayDeque<MockResponse>>()
    private var clock = 1_000L
    private var phoneText = (1..200).joinToString(" ") { "word" }
    private var readerBroken = false
    private var token: String? = "cap-api-test"
    private var firecrawlKey: String? = null
    private lateinit var file: File
    private lateinit var store: SaveStore

    @Before
    fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                val queue = replies[request.url.encodedPath] ?: return MockResponse(code = 500)
                return if (queue.size > 1) queue.removeFirst() else queue.first()
            }
        }
        server.start()
        file = File(folder.root, "saves.json")
        store = SaveStore(file) { clock }
        reply("/page", "<html></html>")
        reply("/space", """{"id":"space-1","title":"Notes"}""")
        reply("/object/url", """{"id":"obj-1"}""")
        reply("/blocks/append", """{"id":"obj-1"}""")
    }

    @After
    fun stop() = server.close()

    private fun reply(path: String, body: String, code: Int = 200) =
        replies.getOrPut(path) { ArrayDeque() }.apply { clear() }.add(MockResponse(code = code, body = body))

    private fun then(path: String, body: String, code: Int = 200) =
        replies.getValue(path).add(MockResponse(code = code, body = body))

    private fun processor() = SaveProcessor(
        store = store,
        downloader = Downloader(client = offline),
        phoneReader = { _, _ ->
            check(!readerBroken)
            PageContent(markdown = phoneText, title = "A title")
        },
        config = { Config(token, firecrawlKey, firecrawlKey != null, null) },
        rememberSpaceId = {},
        capacitiesUrl = server.url("/"),
        firecrawlUrl = server.url("/"),
        now = { clock },
    )

    private fun process(id: String) = runBlocking { processor().process(id) }

    private fun pageUrl() = server.url("/page").toString()

    private fun sent(path: String) = requests.filter { it.url.encodedPath == path }

    /** A public address whose page never downloads: tests do not touch the network. */
    private val publicUrl = "https://nothing.invalid/post"

    private val offline = OkHttpClient.Builder()
        .addInterceptor { chain ->
            if (chain.request().url.host == "nothing.invalid") throw IOException("offline")
            chain.proceed(chain.request())
        }
        .build()

    private fun exhaustDownloads(id: String) {
        repeat(2) { assertTrue(process(id) is Outcome.Retry) }
    }

    @Test
    fun savesAPageAsAWeblink() {
        val id = store.intake(pageUrl()).record.id
        val record = (process(id) as Outcome.Saved).record
        assertEquals("obj-1", record.objectId)
        assertEquals("space-1", record.spaceId)
        assertEquals(Reader.PHONE, record.reader)
        assertEquals("A title", record.title)
        assertNull(record.draft)
        assertEquals(1, sent("/object/url").size)
    }

    @Test
    fun theLinkIsOnDiskBeforeAnythingElse() {
        val record = store.intake(pageUrl()).record
        assertEquals(record, SaveStore(file).get(record.id))
        assertEquals(0, requests.size)
    }

    @Test
    fun aRetryRepeatsTheSameWrite() {
        val id = store.intake(pageUrl()).record.id
        reply("/object/url", "{}", 503)
        then("/object/url", """{"id":"obj-1"}""")
        assertTrue(process(id) is Outcome.Retry)
        phoneText = "the page changed"
        store = SaveStore(file) { clock }
        assertTrue(process(id) is Outcome.Saved)
        val (first, second) = sent("/object/url")
        assertEquals(first.headers["Idempotency-Key"], second.headers["Idempotency-Key"])
        assertEquals(first.body, second.body)
        assertEquals(1, sent("/page").size)
    }

    @Test
    fun aRateLimitSaysHowLongToWait() {
        val id = store.intake(pageUrl()).record.id
        replies.getValue("/object/url").apply {
            clear()
            add(MockResponse.Builder().code(429).addHeader("RateLimit", "limit=10, remaining=0, reset=17").build())
        }
        assertEquals(Outcome.Retry(17), process(id))
        assertEquals(Status.PENDING, store.get(id)?.status)
    }

    @Test
    fun afterADayItLooksForTheObjectBeforeCreating() {
        val id = store.intake(pageUrl()).record.id
        reply("/object/url", "{}", 503)
        assertTrue(process(id) is Outcome.Retry)
        clock += 25 * 60 * 60 * 1000
        reply("/objects/search", """{"results":[{"id":"other"},{"id":"mine"}]}""")
        reply("/object", """{"properties":{"media_URLReference":{"url":{"value":"https://example.org/"}}}}""")
        then("/object", """{"properties":{"media_URLReference":{"url":{"value":"${pageUrl()}"}}}}""")
        assertEquals("mine", (process(id) as Outcome.Saved).record.objectId)
        assertEquals(1, sent("/object/url").size)
    }

    @Test
    fun afterADayItCreatesWithANewKeyWhenNothingMatches() {
        val id = store.intake(pageUrl()).record.id
        reply("/object/url", "{}", 503)
        then("/object/url", """{"id":"obj-2"}""")
        process(id)
        clock += 25 * 60 * 60 * 1000
        reply("/objects/search", """{"results":[]}""")
        assertEquals("obj-2", (process(id) as Outcome.Saved).record.objectId)
        val (first, second) = sent("/object/url")
        assertNotEquals(first.headers["Idempotency-Key"], second.headers["Idempotency-Key"])
    }

    @Test
    fun anUnreachablePageIsRetriedThenSavedAsALink() {
        reply("/page", "", 503)
        val id = store.intake(pageUrl()).record.id
        exhaustDownloads(id)
        val record = (process(id) as Outcome.Saved).record
        assertTrue(record.linkOnly)
        assertTrue(sent("/object/url").single().body!!.utf8().contains("Link only"))
    }

    @Test
    fun aMissingPageIsSavedAsALinkAtOnce() {
        reply("/page", "", 404)
        val id = store.intake(pageUrl()).record.id
        assertTrue((process(id) as Outcome.Saved).record.linkOnly)
    }

    @Test
    fun aPageThatBreaksTheReaderIsSavedAsALink() {
        readerBroken = true
        val id = store.intake(pageUrl()).record.id
        assertTrue((process(id) as Outcome.Saved).record.linkOnly)
    }

    @Test
    fun refusedTextFallsBackToTheLink() {
        reply("/object/url", """{"code":"cap_invalid_input"}""", 400)
        then("/object/url", """{"id":"obj-1"}""")
        val id = store.intake(pageUrl()).record.id
        assertTrue(process(id) is Outcome.Retry)
        assertTrue((process(id) as Outcome.Saved).record.linkOnly)
    }

    @Test
    fun usesFirecrawlWhenThePhoneFindsNothing() {
        firecrawlKey = "fc-test"
        reply("/v2/scrape", """{"data":{"markdown":"From Firecrawl","metadata":{"title":"F"}}}""")
        val id = store.intake(publicUrl).record.id
        exhaustDownloads(id)
        val record = (process(id) as Outcome.Saved).record
        assertEquals(Reader.FIRECRAWL, record.reader)
        assertEquals("F", record.title)
    }

    @Test
    fun doesNotSendALocalPageToFirecrawl() {
        firecrawlKey = "fc-test"
        phoneText = "short"
        val id = store.intake(pageUrl()).record.id
        assertEquals(Reader.PHONE, (process(id) as Outcome.Saved).record.reader)
        assertTrue(sent("/v2/scrape").isEmpty())
    }

    @Test
    fun retryWithFirecrawlAppendsToTheSameObject() {
        val id = store.intake(publicUrl).record.id
        exhaustDownloads(id)
        assertTrue((process(id) as Outcome.Saved).record.linkOnly)

        firecrawlKey = "fc-test"
        reply("/v2/scrape", """{"data":{"markdown":"From Firecrawl"}}""")
        reply("/blocks/append", "{}", 503)
        then("/blocks/append", """{"id":"obj-1"}""")
        assertTrue(store.retryWithFirecrawl(id))
        assertTrue(process(id) is Outcome.Retry)
        val record = (process(id) as Outcome.Saved).record

        assertEquals(Reader.FIRECRAWL, record.reader)
        assertEquals("obj-1", record.objectId)
        assertEquals(1, sent("/object/url").size)
        assertEquals(1, sent("/v2/scrape").size)
        val (first, second) = sent("/blocks/append")
        assertEquals(first.headers["Idempotency-Key"], second.headers["Idempotency-Key"])
    }

    @Test
    fun aFailedFirecrawlRetryKeepsTheLink() {
        val id = store.intake(publicUrl).record.id
        exhaustDownloads(id)
        process(id)
        firecrawlKey = "fc-test"
        reply("/v2/scrape", "{}", 402)
        store.retryWithFirecrawl(id)
        val record = (process(id) as Outcome.Failed).record
        assertTrue(record.linkOnly)
        assertEquals("obj-1", record.objectId)
    }

    @Test
    fun aMissingOrRejectedTokenKeepsTheLink() {
        token = null
        val id = store.intake(pageUrl()).record.id
        assertTrue(process(id) is Outcome.Failed)
        assertEquals(Status.FAILED, store.get(id)?.status)

        token = "cap-api-test"
        reply("/space", "{}", 401)
        assertTrue(store.retry(id))
        assertTrue((process(id) as Outcome.Failed).record.error!!.contains("token"))

        reply("/space", """{"id":"space-1"}""")
        store.retry(id)
        assertTrue(process(id) is Outcome.Saved)
    }

    @Test
    fun sharingASavedLinkAgainAsksFirst() {
        val id = store.intake(pageUrl()).record.id
        assertEquals(id, store.intake(pageUrl()).record.id)
        process(id)
        val again = store.intake(pageUrl())
        assertTrue(again is Intake.AlreadySaved)
        assertEquals(again.record.id, store.intake(pageUrl()).record.id)
        assertEquals(Outcome.Nothing, process(again.record.id))
        assertEquals(1, sent("/object/url").size)

        assertTrue(store.saveAgain(again.record.id))
        assertTrue(process(again.record.id) is Outcome.Saved)
        assertEquals(2, sent("/object/url").size)
    }

    @Test
    fun aDamagedFileIsKeptAside() {
        file.writeText("not json")
        assertTrue(SaveStore(file).records.value.isEmpty())
        assertTrue(folder.root.list()!!.any { it.startsWith("saves.json.unreadable-") })
    }
}
