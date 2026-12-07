package com.lamboorg.mail.ui

import android.annotation.SuppressLint
import android.graphics.Color as AColor
import android.net.Uri
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.lamboorg.mail.core.HtmlCleaner
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayInputStream
import java.net.URLDecoder

private fun empty() = WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

/** Can this WebView darken e-mails itself (Chromium's algorithmic darkening)? */
fun canDarkenEmails(): Boolean = WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)

/**
 * A message body. JavaScript is off; every network request goes through [intercept] so nothing
 * loads from the internet unless you allowed it (and then only through Proton's proxy).
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun EmailBody(
    html: String,
    dark: Boolean,
    darken: Boolean,
    allowRemote: Boolean,
    allowEmbedded: Boolean,
    loadInline: suspend (String) -> Pair<String, ByteArray>?,
    loadRemote: suspend (String) -> ByteArray?,
    onLink: (Uri) -> Unit,
    modifier: Modifier = Modifier,
) {
    val useDarkening = dark && darken && canDarkenEmails()
    // Without darkening, a dark app shows the e-mail on a white card so dark text stays readable.
    val paper = dark && !useDarkening
    val doc = remember(html, useDarkening) { wrap(html, useDarkening) }
    AndroidView(
        factory = { ctx ->
            WebView(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                settings.javaScriptEnabled = false
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.domStorageEnabled = false
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true
                settings.setSupportZoom(true)
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                settings.textZoom = 100
                settings.cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                overScrollMode = WebView.OVER_SCROLL_NEVER
                setBackgroundColor(if (paper) AColor.WHITE else AColor.TRANSPARENT)
                if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                    WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, useDarkening)
                }
            }
        },
        update = { w ->
            w.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    onLink(request.url)
                    return true
                }

                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val url = request.url
                    val scheme = url.scheme?.lowercase()
                    if (scheme != "http" && scheme != "https") return null
                    if (url.host == HtmlCleaner.LOCAL_HOST) {
                        if (!allowEmbedded) return empty()
                        val cid = URLDecoder.decode(url.path.orEmpty().removePrefix("/cid/"), "UTF-8")
                        val img = runCatching { runBlocking { loadInline(cid) } }.getOrNull() ?: return empty()
                        return WebResourceResponse(img.first, null, ByteArrayInputStream(img.second))
                    }
                    if (!allowRemote) return empty()
                    val bytes = runCatching { runBlocking { loadRemote(url.toString()) } }.getOrNull() ?: return empty()
                    return WebResourceResponse(guessMime(url.toString(), bytes), null, ByteArrayInputStream(bytes))
                }
            }
            if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                WebSettingsCompat.setAlgorithmicDarkeningAllowed(w.settings, useDarkening)
            }
            w.setBackgroundColor(if (paper) AColor.WHITE else AColor.TRANSPARENT)
            val key = doc.hashCode() * 31 + (if (allowRemote) 1 else 0) + (if (allowEmbedded) 2 else 0)
            if (w.tag != key) {
                w.tag = key
                w.loadDataWithBaseURL("https://${HtmlCleaner.LOCAL_HOST}/", doc, "text/html", "utf-8", null)
            }
        },
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .then(if (paper) Modifier.clip(RoundedCornerShape(14.dp)).background(Color.White).padding(10.dp) else Modifier),
    )
}

private fun guessMime(url: String, bytes: ByteArray): String = when {
    bytes.size > 3 && bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() -> "image/png"
    bytes.size > 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "image/jpeg"
    bytes.size > 3 && bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() -> "image/gif"
    bytes.size > 12 && String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP" -> "image/webp"
    url.contains(".svg", true) -> "image/svg+xml"
    else -> "application/octet-stream"
}

private fun wrap(body: String, darkened: Boolean): String = """<!doctype html><html><head>
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="script-src 'none'; object-src 'none'; frame-src 'none'; form-action 'none'">
<style>
html,body{margin:0;padding:0;}
body{font-family:Roboto,'Segoe UI',Helvetica,Arial,sans-serif;font-size:15px;line-height:1.5;color:#151517;word-wrap:break-word;overflow-wrap:anywhere;background:${if (darkened) "#ffffff" else "transparent"};}
img{max-width:100%!important;height:auto;}
table{max-width:100%;}
pre{white-space:pre-wrap;}
a{color:#2f6fed;}
blockquote{margin:10px 0 10px 2px;padding-left:12px;border-left:3px solid #d7d7dc;color:#55555c;}
.lm-plain{white-space:normal;font-size:15px;}
.lm-quote-toggle{display:none;}
.lm-quote-dots{display:inline-block;padding:0 12px;line-height:22px;border-radius:11px;background:#ececef;color:#55555c;font-size:13px;letter-spacing:2px;margin:8px 0;}
.lm-quote-toggle:not(:checked) ~ .lm-quote-body{display:none;}
</style></head><body>$body</body></html>"""
