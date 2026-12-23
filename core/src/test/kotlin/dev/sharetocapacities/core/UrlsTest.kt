package dev.sharetocapacities.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlsTest {
    @Test
    fun takesTheFirstUrlFromSharedText() {
        assertEquals(
            "https://example.com/a?b=1",
            Urls.extract("Read this: https://example.com/a?b=1. And https://example.org"),
        )
        assertEquals("http://example.com/", Urls.extract("(see HTTP://Example.com)"))
        assertEquals(
            "https://en.wikipedia.org/wiki/Kotlin_(language)",
            Urls.extract("https://en.wikipedia.org/wiki/Kotlin_(language)"),
        )
    }

    @Test
    fun rejectsTextWithoutAUsableUrl() {
        assertNull(Urls.extract(null))
        assertNull(Urls.extract("no link here"))
        assertNull(Urls.extract("ftp://example.com/x file:///etc/passwd javascript:alert(1)"))
        assertNull(Urls.extract("https://" ))
        assertNull(Urls.extract("https://example.com/" + "a".repeat(3000)))
    }

    @Test
    fun removesCredentials() {
        assertEquals("https://example.com/x", Urls.extract("https://user:pw@example.com/x"))
    }

    @Test
    fun onlyPublicUrlsMayLeaveThePhone() {
        listOf(
            "https://example.com/post",
            "http://93.184.216.34/",
            "https://[2606:4700::1111]/",
            "https://example.com/search?q=token",
        ).forEach { assertTrue(it, Urls.isPublic(it)) }

        listOf(
            "http://localhost:8080/",
            "http://app.localhost/",
            "http://router/",
            "http://printer.local/",
            "http://nas.home.arpa/",
            "http://127.0.0.1/",
            "http://2130706433/",
            "http://0x7f.0.0.1/",
            "http://10.1.2.3/",
            "http://172.20.0.1/",
            "http://192.168.1.1/",
            "http://169.254.169.254/latest",
            "http://100.64.0.1/",
            "http://[::1]/",
            "http://[fe80::1]/",
            "http://[fd00::1]/",
            "http://[::ffff:192.168.0.1]/",
            "https://user:pw@example.com/",
            "https://example.com/reset?token=abc",
            "https://example.com/cb#access_token=abc",
            "https://bucket.s3.amazonaws.com/f?X-Amz-Signature=abc",
            "https://example.com/a?auth_token=1",
            "https://example.com/a?authtoken=1",
            "https://example.com/a?code=1",
            "https://example.com/a?Key=1",
            "https://example.com/a?reset_token=1",
            "https://example.com/a?ticket=1",
            "https://example.com/a?invite=1",
            "https://example.com/#/reset?token=abc",
            "https://example.com/#!/doc?x=1&key=abc",
        ).forEach { assertFalse(it, Urls.isPublic(it)) }
    }
}
