package dev.sharetocapacities.core

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class Firecrawl(
    private val apiKey: String,
    private val baseUrl: HttpUrl = "https://api.firecrawl.dev".toHttpUrl(),
    client: OkHttpClient = OkHttpClient(),
) {
    private val client = client.newBuilder()
        .followRedirects(false)
        .callTimeout(90, TimeUnit.SECONDS)
        .build()

    /** Null if the URL may not be sent out, or Firecrawl could not return any text. */
    suspend fun scrape(url: String): PageContent? {
        if (!Urls.isPublic(url)) return null
        val body = buildJsonObject {
            put("url", url)
            putJsonArray("formats") { add("markdown") }
            put("onlyMainContent", true)
        }
        val request = Request.Builder()
            .url(baseUrl.newBuilder().addPathSegments("v2/scrape").build())
            .header("Authorization", "Bearer $apiKey")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        return withContext(Dispatchers.IO) {
            try {
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use null
                    val json = Json.parseToJsonElement(response.textUpTo(MAX_RESPONSE)) as? JsonObject
                    val data = json?.child("data") ?: return@use null
                    val markdown = data.string("markdown")?.takeIf { it.isNotBlank() } ?: return@use null
                    val metadata = data.child("metadata")
                    PageContent(
                        markdown = markdown,
                        title = metadata?.string("title"),
                        description = metadata?.string("description"),
                    )
                }
            } catch (e: IOException) {
                null
            } catch (e: SerializationException) {
                null
            }
        }
    }

    private companion object {
        const val MAX_RESPONSE = 10L * 1024 * 1024
    }
}
