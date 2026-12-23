package dev.sharetocapacities.core

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

data class Space(val id: String, val title: String)

sealed class CapacitiesError(message: String) : Exception(message) {
    class Unauthorized : CapacitiesError("Capacities did not accept the token. Enter a new one.")
    class NoWriteAccess : CapacitiesError("The token has no write access. Create one with write access.")
    class QuotaReached : CapacitiesError("Your Capacities object creation quota is used up.")
    class RateLimited(val resetSeconds: Long) : CapacitiesError("Capacities rate limit reached.")
    class Temporary(message: String) : CapacitiesError(message)
    class Invalid(message: String) : CapacitiesError(message)
    class NotFound : CapacitiesError("Not found in Capacities.")
}

/** Capacities API v1. https://developers.capacities.io/api/reference */
class Capacities(
    private val token: String,
    private val baseUrl: HttpUrl = "https://api.capacities.io".toHttpUrl(),
    client: OkHttpClient = OkHttpClient(),
) {
    private val client = client.newBuilder()
        .followRedirects(false)
        .callTimeout(60, TimeUnit.SECONDS)
        .build()

    suspend fun space(): Space {
        val json = send(request("space"))
        return Space(json.required("id"), json.string("title").orEmpty())
    }

    /** POST /object/url. Returns the id of the new Weblink. */
    suspend fun createWeblink(
        url: String,
        title: String,
        description: String?,
        markdown: String,
        idempotencyKey: String,
    ): String {
        val body = buildJsonObject {
            put("url", url)
            putJsonObject("properties") {
                putJsonObject("title") {
                    put("type", "title")
                    putJsonObject("title") { put("value", title) }
                }
                if (description != null) putJsonObject("description") {
                    put("type", "text")
                    putJsonObject("text") { put("value", description) }
                }
            }
            put("markdown", markdown)
        }
        return send(request("object/url").post(body, idempotencyKey)).required("id")
    }

    /** POST /blocks/append, into the notes of a Weblink. */
    suspend fun appendNotes(objectId: String, markdown: String, idempotencyKey: String) {
        val body = buildJsonObject {
            put("id", objectId)
            put("propertyId", NOTES)
            put("markdown", markdown)
        }
        send(request("blocks/append").post(body, idempotencyKey))
    }

    data class Found(val id: String, val title: String)

    /** POST /objects/search among Weblinks. */
    suspend fun searchWeblinks(title: String): List<Found> {
        val body = buildJsonObject {
            put("query", title.take(512))
            put("limit", 50)
            putJsonArray("structureIds") { add("MediaWebResource") }
        }
        val results = send(request("objects/search").post(body, null))["results"] as? JsonArray
        return results.orEmpty().mapNotNull { result ->
            val obj = result as? JsonObject ?: return@mapNotNull null
            Found(obj.string("id") ?: return@mapNotNull null, obj.string("title").orEmpty())
        }
    }

    /** GET /object. */
    suspend fun getObject(id: String): JsonObject =
        send(request("object", "id" to id))

    fun weblinkUrl(obj: JsonObject): String? =
        obj.child("properties")?.child("media_URLReference")?.child("url")?.string("value")

    /** Whether any notes block of the object starts with [text]. */
    fun notesContain(obj: JsonObject, text: String): Boolean {
        fun search(element: JsonElement?): Boolean = when (element) {
            is JsonObject -> element.string("text")?.startsWith(text) == true || element.values.any(::search)
            is JsonArray -> element.any(::search)
            else -> false
        }
        return search(obj.child("blocks")?.get(NOTES))
    }

    private fun request(path: String, vararg query: Pair<String, String>): Request.Builder {
        val url = baseUrl.newBuilder().addPathSegments(path)
        query.forEach { (name, value) -> url.addQueryParameter(name, value) }
        return Request.Builder().url(url.build()).header("Authorization", "Bearer $token")
    }

    private fun Request.Builder.post(body: JsonObject, idempotencyKey: String?): Request.Builder {
        idempotencyKey?.let { header("Idempotency-Key", it) }
        return post(body.toString().toRequestBody("application/json".toMediaType()))
    }

    private suspend fun send(builder: Request.Builder): JsonObject = withContext(Dispatchers.IO) {
        try {
            client.newCall(builder.build()).execute().use { response ->
                val text = response.textUpTo(MAX_RESPONSE)
                if (!response.isSuccessful) throw error(response, text)
                Json.parseToJsonElement(text) as? JsonObject
                    ?: throw CapacitiesError.Temporary("Unexpected response from Capacities.")
            }
        } catch (e: IOException) {
            throw CapacitiesError.Temporary("Could not reach Capacities.")
        } catch (e: SerializationException) {
            throw CapacitiesError.Temporary("Unexpected response from Capacities.")
        }
    }

    private fun error(response: Response, text: String): CapacitiesError {
        val json = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
        val detail = json?.string("message")?.take(300)
        return when (response.code) {
            401 -> CapacitiesError.Unauthorized()
            403 -> if (text.contains("objectCreationQuotaReached", ignoreCase = true)) {
                CapacitiesError.QuotaReached()
            } else {
                CapacitiesError.NoWriteAccess()
            }
            404 -> CapacitiesError.NotFound()
            429 -> CapacitiesError.RateLimited(resetSeconds(response))
            400, 413, 422 -> CapacitiesError.Invalid(detail ?: "Capacities rejected the request.")
            else -> CapacitiesError.Temporary("Capacities is unavailable (HTTP ${response.code}).")
        }
    }

    // RateLimit: limit=5, remaining=0, reset=43
    private fun resetSeconds(response: Response): Long =
        response.header("RateLimit")
            ?.let { Regex("""reset\s*=\s*(\d+)""").find(it) }
            ?.groupValues?.get(1)?.toLongOrNull()
            ?: 60

    private companion object {
        const val NOTES = "media_notes"
        const val MAX_RESPONSE = 10L * 1024 * 1024
    }
}

internal fun JsonObject.string(name: String): String? = (get(name) as? JsonPrimitive)?.contentOrNull

internal fun JsonObject.child(name: String): JsonObject? = get(name) as? JsonObject

private fun JsonObject.required(name: String): String =
    string(name) ?: throw CapacitiesError.Temporary("Unexpected response from Capacities.")
