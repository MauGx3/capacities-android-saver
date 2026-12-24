package dev.sharetocapacities.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The boundary with the script that runs Defuddle (app/src/main/assets/extract.js). */
object Extraction {
    /** The call to evaluate. Page content only ever appears inside JSON string literals. */
    fun call(html: String, url: String): String =
        "shareExtract(${JsonPrimitive(html)}, ${JsonPrimitive(url)})"

    /**
     * Reads what WebView.evaluateJavascript hands back: the returned string, itself JSON encoded.
     * Null if the script failed or found nothing.
     */
    fun parse(result: String?): PageContent? = runCatching {
        val inner = Json.parseToJsonElement(result!!) as JsonPrimitive
        check(inner.isString)
        val json = Json.parseToJsonElement(inner.content) as JsonObject
        fun field(name: String) = json.string(name)?.takeIf { it.isNotBlank() }
        PageContent(
            markdown = field("content").orEmpty(),
            title = field("title"),
            author = field("author"),
            published = field("published"),
            description = field("description"),
        )
    }.getOrNull()
}
