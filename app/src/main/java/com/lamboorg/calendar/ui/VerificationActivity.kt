package com.lamboorg.calendar.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.ZoomOutMap
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lamboorg.calendar.LamboorgApp
import com.lamboorg.calendar.ui.components.IconBtn
import com.lamboorg.calendar.ui.components.SoftButton
import com.lamboorg.calendar.ui.theme.L
import com.lamboorg.calendar.ui.theme.LamboorgTheme

/**
 * Proton's human verification page (puzzle, email or SMS code) as a full-screen window
 * with scrolling and pinch-zoom. It has to run inside the app: only here can the page
 * hand its result token back to the sign-in.
 */
class VerificationActivity : ComponentActivity() {
    private var web: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra(EXTRA_URL)
        if (url == null || !url.startsWith("https://")) { finish(); return }
        val prefs = (application as LamboorgApp).graph.prefs

        setContent {
            val appSettings by prefs.settings.collectAsStateWithLifecycle()
            LamboorgTheme(appSettings.theme) {
                val c = L.colors
                Column(Modifier.fillMaxSize().background(c.page).statusBarsPadding().navigationBarsPadding().imePadding()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconBtn(Icons.Rounded.Close, "Cancel", { finish() })
                        Text(
                            "Proton verification", color = c.text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
                            modifier = Modifier.weight(1f),
                        )
                        SoftButton("Shrink page", { web?.let { shrink(it) } }, icon = Icons.Rounded.ZoomOutMap)
                        IconBtn(Icons.Rounded.Refresh, "Reload", { web?.reload() })
                    }
                    Text(
                        "Puzzle cut off? Tap Shrink page, then pinch to zoom in on it.",
                        color = c.text3, fontSize = 12.sp, modifier = Modifier.padding(start = 16.dp, bottom = 4.dp),
                    )
                    AndroidView(
                        factory = { ctx ->
                            WebView(ctx).apply {
                                web = this
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.allowFileAccess = false
                                settings.allowContentAccess = false
                                settings.useWideViewPort = true
                                settings.loadWithOverviewMode = true
                                settings.setSupportZoom(true)
                                settings.builtInZoomControls = true
                                settings.displayZoomControls = false
                                settings.textZoom = 100
                                isVerticalScrollBarEnabled = true
                                isHorizontalScrollBarEnabled = true
                                addJavascriptInterface(Bridge(), "LamboorgHV")
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                                        !(request.url.scheme == "https" && isProtonHost(request.url.host))

                                    override fun onPageFinished(view: WebView, url: String?) {
                                        view.evaluateJavascript(LISTENER, null)
                                    }
                                }
                                loadUrl(url)
                            }
                        },
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                }
            }
        }
    }

    /** Lays the page out like a desktop browser (wide) and zooms out until it fits the screen. */
    private fun shrink(w: WebView) {
        w.evaluateJavascript(SHRINK, null)
        w.postDelayed({ while (w.zoomOut()) { } }, 400)
    }

    override fun onDestroy() {
        web?.destroy()
        web = null
        super.onDestroy()
    }

    private inner class Bridge {
        @JavascriptInterface
        fun onToken(token: String, type: String) {
            runOnUiThread {
                setResult(RESULT_OK, Intent().putExtra(EXTRA_TOKEN, token).putExtra(EXTRA_TYPE, type))
                finish()
            }
        }
    }

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_TOKEN = "token"
        const val EXTRA_TYPE = "type"

        fun intent(context: Context, url: String) = Intent(context, VerificationActivity::class.java).putExtra(EXTRA_URL, url)

        private fun isProtonHost(host: String?): Boolean =
            host != null && (host == "proton.me" || host.endsWith(".proton.me") || host == "protonmail.com" || host.endsWith(".protonmail.com"))

        private const val SHRINK = """
(function () {
  var m = document.querySelector('meta[name=viewport]');
  if (!m) { m = document.createElement('meta'); m.name = 'viewport'; document.head.appendChild(m); }
  m.setAttribute('content', 'width=1100, initial-scale=0.3, minimum-scale=0.1, user-scalable=yes');
  document.documentElement.style.overflow = 'auto';
  document.body.style.overflow = 'auto';
  document.body.style.minHeight = '100%';
})();
"""

        /** Forwards the page's result message (only from Proton origins) to the app. */
        private const val LISTENER = """
(function () {
  if (window.__lamboorgHv) return;
  window.__lamboorgHv = true;
  var pending = null, timer = null;
  function send(t, ty) { pending = null; clearTimeout(timer); LamboorgHV.onToken(String(t), String(ty || 'captcha')); }
  window.addEventListener('message', function (e) {
    if (!/^https:\/\/([a-z0-9-]+\.)*(proton\.me|protonmail\.com)$/.test(e.origin)) return;
    var d = e.data;
    if (typeof d === 'string') { try { d = JSON.parse(d); } catch (x) { return; } }
    if (!d) return;
    if (d.type === 'HUMAN_VERIFICATION_SUCCESS' && d.payload && d.payload.token) {
      send(d.payload.token, d.payload.type);
    } else if (d.type === 'pm_captcha' && d.token) {
      // Prefer the page's final result if it follows shortly; fall back to the puzzle's token.
      pending = d.token;
      clearTimeout(timer);
      timer = setTimeout(function () { if (pending) send(pending, 'captcha'); }, 1500);
    }
  });
})();
"""
    }
}
