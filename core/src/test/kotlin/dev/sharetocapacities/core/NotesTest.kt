package dev.sharetocapacities.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotesTest {
    private fun words(n: Int) = PageContent(markdown = (1..n).joinToString(" ") { "word$it" })

    @Test
    fun putsAuthorAndDateAboveTheText() {
        val page = PageContent(markdown = "Body", author = "Ana", published = "2026-01-02")
        assertEquals("Author: Ana\n\nPublished: 2026-01-02\n\nBody", Notes.body(page))
    }

    @Test
    fun marksAPageWithoutTextAsLinkOnly() {
        assertEquals(Notes.LINK_ONLY, Notes.body(null))
        assertEquals(Notes.LINK_ONLY, Notes.body(PageContent(markdown = "  ", author = "Ana")))
        assertEquals("example.com/a", Notes.title(null, "https://example.com/a/"))
    }

    @Test
    fun cutsLongNotesAndSaysSo() {
        val body = Notes.body(PageContent(markdown = "x".repeat(Notes.MAX_CHARS + 10)))
        assertEquals(Notes.MAX_CHARS, body.length)
        assertTrue(body.endsWith(Notes.CUT_LINE))
        val exact = "y".repeat(Notes.MAX_CHARS)
        assertEquals(exact, Notes.limit(exact))
    }

    @Test
    fun doesNotSplitAnEmojiWhenCutting() {
        val body = Notes.limit("a" + "\uD83D\uDE00".repeat(Notes.MAX_CHARS))
        assertTrue(body.length <= Notes.MAX_CHARS)
        assertTrue(!body.substringBefore("\n\n").last().isHighSurrogate())
    }

    @Test
    fun thinMeansUnderAbout150Words() {
        assertTrue(Notes.isThin(null))
        assertTrue(Notes.isThin(words(149)))
        assertTrue(!Notes.isThin(words(150)))
        assertTrue(!Notes.isThin(PageContent(markdown = "字".repeat(200))))
    }

    @Test
    fun choosesTheFullerReading() {
        assertEquals(Reader.PHONE, Notes.choose(words(20), null).second)
        assertEquals(Reader.PHONE, Notes.choose(words(20), words(20)).second)
        assertEquals(Reader.FIRECRAWL, Notes.choose(words(20), words(300)).second)
        val (page, reader) = Notes.choose(null, null)
        assertNull(page)
        assertEquals(Reader.NONE, reader)
        val merged = Notes.choose(PageContent(markdown = "", author = "Ana"), words(5)).first
        assertEquals("Ana", merged?.author)
    }

    @Test
    fun readsTheScriptResult() {
        val inner = """{"title":"T","content":"Hello","author":""}"""
        val page = Extraction.parse(kotlinx.serialization.json.JsonPrimitive(inner).toString())
        assertEquals(PageContent(markdown = "Hello", title = "T"), page)
        assertNull(Extraction.parse("null"))
        assertNull(Extraction.parse(null))
        assertTrue(Extraction.call("</script>\"", "https://e.com/").startsWith("shareExtract(\"</script>\\\""))
    }
}
