package dev.sharetocapacities.core

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object Urls {
    private const val MAX_LENGTH = 2048
    private val candidate = Regex("""https?://[^\s<>"`]+""", RegexOption.IGNORE_CASE)

    /**
     * The first usable http(s) URL in shared text, normalised. User names and passwords written
     * into the URL are removed, so they are never stored or sent anywhere.
     */
    fun extract(text: String?): String? =
        candidate.findAll(text.orEmpty())
            .mapNotNull { normalize(trimPunctuation(it.value)) }
            .firstOrNull()

    fun normalize(url: String): String? {
        val parsed = url.toHttpUrlOrNull() ?: return null
        val clean = parsed.newBuilder().username("").password("").build().toString()
        return clean.takeIf { it.length <= MAX_LENGTH }
    }

    private fun trimPunctuation(raw: String): String {
        var url = raw
        while (url.isNotEmpty()) {
            val last = url.last()
            val unmatched = when (last) {
                ')' -> url.count { it == ')' } > url.count { it == '(' }
                ']' -> url.count { it == ']' } > url.count { it == '[' }
                else -> last in ".,;:!?'}»”’"
            }
            if (!unmatched) break
            url = url.dropLast(1)
        }
        return url
    }

    private val secretParameters = setOf(
        "access_token", "id_token", "refresh_token", "token", "auth", "apikey", "api_key",
        "password", "passwd", "pwd", "secret", "client_secret", "sig", "signature", "jwt",
        "sessionid", "session_id", "x-amz-signature", "x-amz-credential", "x-amz-security-token",
        "x-goog-signature",
    )

    private val privateSuffixes = listOf(
        ".localhost", ".local", ".internal", ".lan", ".home", ".home.arpa", ".intranet", ".corp",
    )

    /** Whether a URL may be handed to an outside service: a public host and no credentials. */
    fun isPublic(url: String): Boolean {
        val parsed = url.toHttpUrlOrNull() ?: return false
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return false
        if (carriesSecret(parsed)) return false
        val host = parsed.host.removeSuffix(".")
        if (':' in host) return isPublicIpv6(host)
        val labels = host.split('.')
        // Single-label names, and anything ending in a number (every IPv4 spelling).
        if (labels.size < 2) return false
        if (labels.last().matches(Regex("""\d+|0[xX][0-9a-fA-F]*"""))) return isPublicIpv4(labels)
        return privateSuffixes.none { host.endsWith(it) }
    }

    private fun carriesSecret(url: HttpUrl): Boolean {
        val fragmentNames = url.fragment.orEmpty().split('&').map { it.substringBefore('=') }
        return (url.queryParameterNames + fragmentNames).any { it.lowercase() in secretParameters }
    }

    private fun isPublicIpv4(labels: List<String>): Boolean {
        if (labels.size != 4) return false
        val parts = labels.map { it.toIntOrNull()?.takeIf { n -> n in 0..255 } ?: return false }
        val (a, b) = parts
        return !(a == 0 || a == 10 || a == 127 || a >= 224 ||
            (a == 100 && b in 64..127) ||
            (a == 169 && b == 254) ||
            (a == 172 && b in 16..31) ||
            (a == 192 && (b == 168 || b == 0)) ||
            (a == 198 && b in 18..19))
    }

    // Only global unicast (2000::/3) counts. That leaves out loopback, link-local, unique-local
    // and IPv4-mapped addresses.
    private fun isPublicIpv6(host: String): Boolean {
        val first = host.substringBefore(':').toIntOrNull(16) ?: return false
        return first in 0x2000..0x3fff
    }
}
