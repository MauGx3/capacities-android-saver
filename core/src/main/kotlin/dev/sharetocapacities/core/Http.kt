package dev.sharetocapacities.core

import java.io.IOException
import okhttp3.Response

/** The response body, or null if it is larger than [maxBytes]. */
internal fun Response.bytesUpTo(maxBytes: Long): ByteArray? {
    val source = body.source()
    if (source.request(maxBytes + 1)) return null
    return source.buffer.readByteArray()
}

internal fun Response.textUpTo(maxBytes: Long): String =
    bytesUpTo(maxBytes)?.decodeToString() ?: throw IOException("Response too large")

/** API keys are header values: printable ASCII with no spaces. */
fun isValidKey(key: String): Boolean = key.isNotEmpty() && key.all { it.code in 0x21..0x7e }
