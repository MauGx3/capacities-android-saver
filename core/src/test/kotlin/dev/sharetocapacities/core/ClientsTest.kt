package dev.sharetocapacities.core

import java.net.InetAddress
import java.net.UnknownHostException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Dns
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class ClientsTest {
    private val server = MockWebServer()
    private lateinit var capacities: Capacities

    @Before
    fun start() {
        server.start()
        capacities = Capacities("cap-api-test", server.url("/"))
    }

    @After
    fun stop() = server.close()

    private fun respond(body: String, code: Int = 200, vararg headers: Pair<String, String>) {
        val response = MockResponse.Builder().code(code).body(body)
        headers.forEach { (name, value) -> response.addHeader(name, value) }
        server.enqueue(response.build())
    }

    private fun json(text: String) = Json.parseToJsonElement(text)

    @Test
    fun createsAWeblinkWithTheDocumentedBody() = runBlocking {
        respond("""{"id":"obj-1","structureId":"MediaWebResource"}""")
        val id = capacities.createWeblink("https://example.com/a", "Title", "About", "Text", "key-1")
        assertEquals("obj-1", id)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/object/url", request.url.encodedPath)
        assertEquals("Bearer cap-api-test", request.headers["Authorization"])
        assertEquals("key-1", request.headers["Idempotency-Key"])
        assertEquals(
            json(
                """{"url":"https://example.com/a","properties":{
                "title":{"type":"title","title":{"value":"Title"}},
                "description":{"type":"text","text":{"value":"About"}}},"markdown":"Text"}""",
            ),
            json(request.body!!.utf8()),
        )
    }

    @Test
    fun appendsMarkdownToTheNotes() = runBlocking {
        respond("""{"id":"obj-1"}""")
        capacities.appendNotes("obj-1", "More", "key-2")
        val request = server.takeRequest()
        assertEquals("/blocks/append", request.url.encodedPath)
        assertEquals("key-2", request.headers["Idempotency-Key"])
        assertEquals(json("""{"id":"obj-1","propertyId":"media_notes","markdown":"More"}"""), json(request.body!!.utf8()))
    }

    @Test
    fun searchesWeblinksAndReadsAnObject() = runBlocking {
        respond("""{"results":[{"id":"a","structureId":"MediaWebResource","title":"T"}]}""")
        respond(
            """{"id":"a","properties":{"media_URLReference":{"type":"url","url":{"value":"https://example.com/"}}},
            "blocks":{"media_notes":[{"type":"TextBlock","tokens":[{"type":"TextToken","text":"Read with Firecrawl"}]}]}}""",
        )
        assertEquals(listOf(Capacities.Found("a", "T")), capacities.searchWeblinks("T"))
        val search = server.takeRequest()
        assertEquals("/objects/search", search.url.encodedPath)
        assertEquals(json("""{"query":"T","limit":50,"structureIds":["MediaWebResource"]}"""), json(search.body!!.utf8()))
        val obj = capacities.getObject("a")
        assertEquals("a", server.takeRequest().url.queryParameter("id"))
        assertEquals("https://example.com/", capacities.weblinkUrl(obj))
        assertTrue(capacities.notesContain(obj, Notes.FIRECRAWL_HEADING))
    }

    @Test
    fun turnsStatusCodesIntoErrors() {
        fun errorFor(code: Int, body: String = "{}", vararg headers: Pair<String, String>): CapacitiesError {
            respond(body, code, *headers)
            try {
                runBlocking { capacities.space() }
            } catch (e: CapacitiesError) {
                return e
            }
            fail("no error for $code")
            throw AssertionError()
        }
        assertTrue(errorFor(401) is CapacitiesError.Unauthorized)
        assertTrue(errorFor(403, """{"code":"objectCreationQuotaReached"}""") is CapacitiesError.QuotaReached)
        assertTrue(errorFor(403, """{"code":"cap_scope_insufficient"}""") is CapacitiesError.NoWriteAccess)
        val limited = errorFor(429, "{}", "RateLimit" to "limit=10, remaining=0, reset=43")
        assertEquals(43L, (limited as CapacitiesError.RateLimited).resetSeconds)
        assertTrue(errorFor(400, """{"message":"bad"}""") is CapacitiesError.Invalid)
        assertTrue(errorFor(503) is CapacitiesError.Temporary)
        assertTrue(errorFor(200, "<html>") is CapacitiesError.Temporary)
    }

    @Test
    fun scrapesThroughFirecrawl() = runBlocking {
        respond("""{"success":true,"data":{"markdown":"Text","metadata":{"title":"T","description":"D"}}}""")
        val page = Firecrawl("fc-test", server.url("/"), dns = resolvesTo("93.184.216.34")).scrape("https://example.com/a")
        assertEquals(PageContent(markdown = "Text", title = "T", description = "D"), page)
        val request = server.takeRequest()
        assertEquals("/v2/scrape", request.url.encodedPath)
        assertEquals("Bearer fc-test", request.headers["Authorization"])
        assertEquals(
            json(
                """{"url":"https://example.com/a","formats":["markdown"],"onlyMainContent":true,
                "parsers":[{"type":"pdf","maxPages":20}],"proxy":"auto"}""",
            ),
            json(request.body!!.utf8()),
        )
    }

    @Test
    fun neverSendsPrivateUrlsToFirecrawl() = runBlocking {
        val firecrawl = Firecrawl("fc-test", server.url("/"))
        assertNull(firecrawl.scrape("http://192.168.0.1/admin"))
        assertNull(firecrawl.scrape("https://example.com/?token=1"))
        assertEquals(0, server.requestCount)
    }

    private fun resolvesTo(vararg addresses: String) = Dns { _ -> addresses.map { InetAddress.getByName(it) } }

    private fun scrapeWith(dns: Dns): PageContent? {
        respond("""{"data":{"markdown":"Text"}}""")
        return runBlocking { Firecrawl("fc-test", server.url("/"), dns = dns).scrape("https://example.com/a") }
    }

    @Test
    fun neverSendsNamesThatResolveToPrivateAddresses() {
        assertNull(scrapeWith(resolvesTo("192.168.1.10")))
        assertNull(scrapeWith(resolvesTo("93.184.216.34", "10.0.0.1")))
        assertNull(scrapeWith(resolvesTo("::1")))
        assertNull(scrapeWith(resolvesTo("fd00::5")))
        assertNull(scrapeWith(resolvesTo("64:ff9b::c0a8:0101")))
        assertNull(scrapeWith(Dns { throw UnknownHostException(it) }))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun sendsNamesThatResolveToPublicAddresses() {
        // The second is how an IPv6-only mobile network presents an IPv4 site.
        assertEquals("Text", scrapeWith(resolvesTo("2606:4700::1111"))?.markdown)
        assertEquals("Text", scrapeWith(resolvesTo("64:ff9b::5db8:d822"))?.markdown)
    }

    @Test
    fun anErrorPageFromFirecrawlIsNotText() = runBlocking {
        respond("""{"data":{"markdown":"Not found","metadata":{"statusCode":404}}}""")
        val firecrawl = Firecrawl("fc-test", server.url("/"), dns = resolvesTo("93.184.216.34"))
        assertNull(firecrawl.scrape("https://example.com/a"))
    }

    @Test
    fun downloadsPagesWithinTheLimit() = runBlocking {
        val downloader = Downloader(maxBytes = 100)
        respond("<p>ok</p>", 200, "Content-Type" to "text/html")
        val page = downloader.get(server.url("/a").toString()) as Download.Page
        assertEquals("<p>ok</p>", page.html)

        respond("x".repeat(101), 200, "Content-Type" to "text/html")
        assertEquals(Download.Unreadable, downloader.get(server.url("/big").toString()))
        respond("%PDF", 200, "Content-Type" to "application/pdf")
        assertEquals(Download.Unreadable, downloader.get(server.url("/pdf").toString()))
        respond("", 404)
        assertEquals(Download.Gone, downloader.get(server.url("/missing").toString()))
        respond("", 503)
        assertEquals(Download.Unavailable, downloader.get(server.url("/busy").toString()))
    }

    @Test
    fun honoursTheCharsetInThePage() = runBlocking {
        val bytes = """<meta charset="iso-8859-1"><p>café</p>""".toByteArray(Charsets.ISO_8859_1)
        server.enqueue(
            MockResponse.Builder().addHeader("Content-Type", "text/html")
                .body(okio.Buffer().write(bytes)).build(),
        )
        val page = Downloader().get(server.url("/").toString()) as Download.Page
        assertTrue(page.html.contains("café"))
    }
}
