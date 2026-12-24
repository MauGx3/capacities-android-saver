package dev.sharetocapacities.core

import kotlinx.serialization.Serializable

/** Which reader produced a save. NONE means a plain link. */
@Serializable
enum class Reader { PHONE, FIRECRAWL, NONE }

data class PageContent(
    val markdown: String,
    val title: String? = null,
    val author: String? = null,
    val published: String? = null,
    val description: String? = null,
)

object Notes {
    const val MAX_CHARS = 200_000
    const val MIN_WORDS = 150
    const val LINK_ONLY = "Link only: the text of this page could not be read."
    const val CUT_LINE = "[Cut at 200,000 characters]"
    const val FIRECRAWL_HEADING = "Read with Firecrawl"
    private const val MAX_TITLE = 500
    private const val MAX_DESCRIPTION = 2000

    // Thai, kana and Han, as explicit ranges, which read the same on Android and the JVM.
    private val cjk = Regex("[\u0E00-\u0E7F\u3040-\u30FF\u3400-\u4DBF\u4E00-\u9FFF\uF900-\uFAFF]")

    /** Words in the text. Scripts written without spaces count one word per character. */
    fun wordCount(text: String): Int =
        cjk.findAll(text).count() +
            cjk.replace(text, " ").split(Regex("""\s+""")).count { word -> word.any(Char::isLetterOrDigit) }

    fun isThin(page: PageContent?): Boolean = page == null || wordCount(page.markdown) < MIN_WORDS

    /** The fuller of the two readings. The phone's wins a tie. */
    fun choose(phone: PageContent?, firecrawl: PageContent?): Pair<PageContent?, Reader> {
        val phoneWords = phone?.let { wordCount(it.markdown) } ?: 0
        val firecrawlWords = firecrawl?.let { wordCount(it.markdown) } ?: 0
        return when {
            firecrawlWords > phoneWords -> firecrawl!!.filledFrom(phone) to Reader.FIRECRAWL
            phoneWords > 0 -> phone to Reader.PHONE
            else -> (phone ?: firecrawl) to Reader.NONE
        }
    }

    private fun PageContent.filledFrom(other: PageContent?) = copy(
        title = title ?: other?.title,
        author = author ?: other?.author,
        published = published ?: other?.published,
        description = description ?: other?.description,
    )

    fun title(page: PageContent?, url: String): String =
        oneLine(page?.title) ?.let { cut(it, MAX_TITLE) }
            ?: cut(url.substringAfter("://").removeSuffix("/"), MAX_TITLE)

    fun description(page: PageContent?): String? =
        oneLine(page?.description)?.let { cut(it, MAX_DESCRIPTION) }

    fun body(page: PageContent?): String {
        val text = page?.markdown?.trim().orEmpty()
        if (text.isEmpty()) return LINK_ONLY
        val header = listOfNotNull(
            oneLine(page?.author)?.let { "Author: $it" },
            oneLine(page?.published)?.let { "Published: $it" },
        )
        return limit((header + text).joinToString("\n\n"))
    }

    fun limit(markdown: String): String {
        if (markdown.length <= MAX_CHARS) return markdown
        val ending = "\n\n$CUT_LINE"
        return cut(markdown, MAX_CHARS - ending.length) + ending
    }

    private fun oneLine(value: String?): String? =
        value?.replace(Regex("""\s+"""), " ")?.trim()?.takeIf { it.isNotEmpty() }

    // Never splits a surrogate pair.
    private fun cut(value: String, max: Int): String {
        if (value.length <= max) return value
        val end = if (value[max - 1].isHighSurrogate()) max - 1 else max
        return value.substring(0, end)
    }
}
