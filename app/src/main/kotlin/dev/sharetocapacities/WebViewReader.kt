package dev.sharetocapacities

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import dev.sharetocapacities.core.Extraction
import dev.sharetocapacities.core.PageContent
import dev.sharetocapacities.core.PhoneReader
import java.io.ByteArrayInputStream
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Runs Defuddle in a hidden WebView. JavaScript is on for our own two scripts only. The page
 * HTML is passed to them as a string and never becomes this WebView's document. The WebView
 * loads nothing and has no JavaScript interface.
 */
class WebViewReader(private val context: Context) : PhoneReader {
    private val oneAtATime = Mutex()

    override suspend fun read(html: String, url: String): PageContent? = oneAtATime.withLock {
        val (shell, scripts) = withContext(Dispatchers.IO) {
            asset("reader.html") to asset("defuddle.full.js") + "\n;\n" + asset("extract.js")
        }
        withContext(Dispatchers.Main) {
            val loaded = CompletableDeferred<Boolean>()
            // Fails on devices without a usable WebView. The link is then saved without text.
            val webView = runCatching { createWebView(loaded) }.getOrNull() ?: return@withContext null
            try {
                webView.loadDataWithBaseURL(null, shell, "text/html", "utf-8", null)
                withTimeoutOrNull(TIMEOUT_MS) {
                    if (!loaded.await()) return@withTimeoutOrNull null
                    webView.evaluate(scripts)
                    Extraction.parse(webView.evaluate(Extraction.call(html, url)))
                }
            } finally {
                webView.destroy()
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(loaded: CompletableDeferred<Boolean>) = WebView(context).apply {
        settings.javaScriptEnabled = true
        settings.blockNetworkLoads = true
        settings.loadsImagesAutomatically = false
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                loaded.complete(true)
            }

            // The main frame is our own reader.html, with its CSP. Everything else is blanked.
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                if (request.isForMainFrame) {
                    null
                } else {
                    WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                loaded.complete(false)
                return true
            }
        }
    }

    // If the renderer dies, the callback never comes and the timeout above ends the wait.
    private suspend fun WebView.evaluate(script: String): String? =
        suspendCancellableCoroutine { continuation ->
            evaluateJavascript(script) { continuation.resume(it) }
        }

    private fun asset(name: String) = context.assets.open(name).bufferedReader().use { it.readText() }

    private companion object {
        const val TIMEOUT_MS = 30_000L
    }
}
