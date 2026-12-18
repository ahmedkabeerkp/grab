package com.kabi.grab

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONTokener
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.concurrent.Executors

/**
 * Secondary extraction, used when yt-dlp says "Unsupported URL" or hits a Cloudflare browser check.
 *
 * It loads the page in a locked-down WebView (a real browser, so a site's normal browser check can
 * run) and WATCHES which media addresses the page requests (HLS .m3u8, DASH .mpd, plain video files).
 * The person picks one, and the existing yt-dlp pipeline downloads it with the same quality rules,
 * reusing the browser session (cookies + user agent) the person just earned.
 *
 * Security: there is NO JavaScript bridge (no addJavascriptInterface). Native code only *reads*
 * results of a fixed script via evaluateJavascript, so page scripts cannot call into the app.
 * Navigation is limited to public http(s) URLs; file/content/intent/javascript schemes are blocked.
 */
class SniffActivity : Activity() {

    companion object {
        const val EXTRA_PAGE = "page"
        const val EXTRA_MODE = "mode"
        private const val MAX_ROWS = 12
        private const val MAX_MANIFEST_BYTES = 256 * 1024

        // Fixed script. Returns [[src, usesEncryptedMediaExtensions], ...] for every <video>/<source>.
        private const val SCAN = "(function(){var o=[];" +
            "document.querySelectorAll('video').forEach(function(v){" +
            "var d=!!v.mediaKeys;var s=v.currentSrc||v.src||'';if(s)o.push([s,d]);else if(d)o.push(['',d]);" +
            "v.querySelectorAll('source').forEach(function(x){if(x.src)o.push([x.src,d]);});});" +
            "return JSON.stringify(o);})()"
    }

    private lateinit var p: Palette
    private lateinit var web: WebView
    private lateinit var list: LinearLayout
    private lateinit var status: TextView

    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val seen = HashSet<String>()
    private var rows = 0
    private var downloadable = 0
    private var protectedFound = false
    private var emeSeen = false
    private var drmUrlHint = false
    private var page = ""
    private var mode = 720
    private var ua = ""
    private var alive = true

    private fun dp(v: Int): Int = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        p = Ui.palette(this)
        page = intent.getStringExtra(EXTRA_PAGE) ?: ""
        mode = intent.getIntExtra(EXTRA_MODE, 720)
        if (!Sniff.isPublicHttpUrl(page)) {
            finish()
            return
        }

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(12), dp(4), dp(12), dp(8))

        val header = LinearLayout(this)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        val back = Ui.iconButton(this, R.drawable.ic_back, p.text, "Back")
        back.setOnClickListener { finish() }
        header.addView(back, LinearLayout.LayoutParams(dp(44), dp(44)))
        val title = TextView(this)
        title.text = "Find video"
        title.textSize = 22f
        title.typeface = Typeface.DEFAULT_BOLD
        title.setTextColor(p.text)
        header.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).also { it.marginStart = dp(4) })
        root.addView(header)

        val hint = TextView(this)
        hint.text = "Finish any browser check, then press play. Videos Grab can download appear below."
        hint.textSize = 13f
        hint.setTextColor(p.muted)
        hint.setPadding(dp(8), dp(2), dp(8), dp(8))
        root.addView(hint)

        web = WebView(this)
        web.setBackgroundColor(p.bg)
        root.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        status = TextView(this)
        status.textSize = 13f
        status.setTextColor(p.muted)
        status.setPadding(dp(8), dp(8), dp(8), dp(4))
        root.addView(status)

        list = LinearLayout(this)
        list.orientation = LinearLayout.VERTICAL
        val scroll = ScrollView(this)
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(150)))

        val retry = Ui.button(this, "Retry this page with this browser session", p.surfaceHigh, p.text, 14, 46)
        retry.textSize = 14f
        retry.setOnClickListener { retryPage() }
        root.addView(retry, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.topMargin = dp(6) })

        setContentView(root)
        Ui.styleWindow(this)
        configureWebView()
        updateStatus()
        web.loadUrl(page)
    }

    private fun configureWebView() {
        val s = web.settings
        s.javaScriptEnabled = true // players need it
        s.domStorageEnabled = true
        s.allowFileAccess = false
        s.allowContentAccess = false
        s.javaScriptCanOpenWindowsAutomatically = false
        s.setSupportMultipleWindows(false)
        s.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        s.mediaPlaybackRequiresUserGesture = true
        ua = s.userAgentString ?: ""
        // Deliberately NO addJavascriptInterface: pages get no way to call into the app.

        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val u = request?.url?.toString() ?: return true
                return !Sniff.isPublicHttpUrl(u) // true = blocked
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                request?.url?.toString()?.let { onRequest(it) }
                return null // let the WebView load it normally
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                scheduleScan()
            }
        }
    }

    // ---------------------------------------------------------------- browser session handoff

    /**
     * Gives yt-dlp the same session this WebView has: cookies (written to a short-lived Netscape cookie
     * file, scoped per host so nothing is sent to other sites) and the same user agent. The service deletes
     * the file when the job ends.
     */
    private fun makeSession(mediaUrl: String?): Session {
        val cm = CookieManager.getInstance()
        val expiry = System.currentTimeMillis() / 1000 + 86_400
        val sb = StringBuilder("# Netscape HTTP Cookie File\n")
        val written = HashSet<String>()
        val urls = listOfNotNull(web.url, page, mediaUrl).distinct().filter { Sniff.isPublicHttpUrl(it) }
        for (u in urls) {
            val host = try { URI(u).host } catch (e: Exception) { null } ?: continue
            val raw = cm.getCookie(u) ?: continue
            val secure = if (u.startsWith("https", ignoreCase = true)) "TRUE" else "FALSE"
            for (kv in raw.split(";")) {
                val i = kv.indexOf('=')
                if (i <= 0) continue
                val name = clean(kv.substring(0, i).trim())
                val value = clean(kv.substring(i + 1).trim())
                if (name.isEmpty() || !written.add("$host|$name")) continue
                sb.append(host).append("\tFALSE\t/\t").append(secure).append('\t').append(expiry)
                    .append('\t').append(name).append('\t').append(value).append('\n')
            }
        }
        val f = File(cacheDir, "cookies-" + System.currentTimeMillis() + ".txt")
        val path = try {
            f.writeText(sb.toString())
            f.absolutePath
        } catch (e: Throwable) {
            null
        }
        return Session(referer = page, ua = ua.ifEmpty { null }, cookies = path)
    }

    private fun clean(s: String): String = s.filter { it != '\t' && it != '\n' && it != '\r' }

    private fun retryPage() {
        val cur = web.url
        if (cur == null || !Sniff.isPublicHttpUrl(cur)) {
            status.text = "The page isn't ready yet."
            return
        }
        DownloadService.start(this, cur, mode, makeSession(null))
        finish()
    }

    // ---------------------------------------------------------------- discovery

    /** Runs on a WebView background thread. */
    private fun onRequest(url: String) {
        if (!Sniff.isPublicHttpUrl(url)) return
        val kind = Sniff.classify(url)
        if (kind == null) {
            if (Sniff.looksLikeDrmUrl(url)) ui.post { drmUrlHint = true; updateStatus() }
            return
        }
        ui.post { consider(url, kind) }
    }

    private fun consider(url: String, kind: Sniff.Kind) {
        if (!alive || rows >= MAX_ROWS) return
        if (!seen.add(url.substringBefore('#'))) return
        if (kind == Sniff.Kind.FILE) {
            addRow(url, kind.label, Sniff.Verdict.Clear)
            return
        }
        // Manifests are read once so DRM can be reported *before* the person tries to download.
        io.execute {
            val text = try { fetchText(url) } catch (e: Throwable) { null }
            var verdict = if (text != null) Sniff.inspectManifest(text) else Sniff.Verdict.Clear
            if (verdict == Sniff.Verdict.Clear && text != null && Sniff.isHlsMaster(text)) {
                // Encryption keys are declared in the variant playlists, so look at the first one too.
                val variant = Sniff.firstVariantUri(text)
                if (variant != null) {
                    val vText = try { fetchText(URL(URL(url), variant).toString()) } catch (e: Throwable) { null }
                    if (vText != null) verdict = Sniff.inspectManifest(vText)
                }
            }
            val label = when {
                kind == Sniff.Kind.HLS && text != null && Sniff.isHlsMaster(text) -> "HLS stream (choose quality)"
                kind == Sniff.Kind.HLS && text != null -> "HLS playlist (single quality)"
                else -> kind.label
            }
            ui.post { if (alive) addRow(url, label, verdict) }
        }
    }

    /** Reads at most 256 KB, public hosts only, redirects re-validated by hand. */
    private fun fetchText(start: String): String? {
        var u = start
        repeat(4) {
            if (!Sniff.isPublicHttpUrl(u)) return null
            val c = URL(u).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 8000
                c.readTimeout = 8000
                c.instanceFollowRedirects = false
                c.setRequestProperty("User-Agent", ua)
                c.setRequestProperty("Referer", page)
                val code = c.responseCode
                if (code in 300..399) {
                    val loc = c.getHeaderField("Location") ?: return null
                    u = URL(URL(u), loc).toString()
                    return@repeat
                }
                if (code !in 200..299) return null
                val buf = ByteArray(MAX_MANIFEST_BYTES)
                var n = 0
                c.inputStream.use { inp ->
                    while (n < buf.size) {
                        val r = inp.read(buf, n, buf.size - n)
                        if (r < 0) break
                        n += r
                    }
                }
                return String(buf, 0, n, Charsets.UTF_8)
            } finally {
                c.disconnect()
            }
        }
        return null
    }

    private fun scheduleScan() {
        ui.removeCallbacks(scan)
        ui.postDelayed(scan, 1500)
    }

    private val scan = object : Runnable {
        override fun run() {
            if (!alive) return
            web.evaluateJavascript(SCAN) { raw -> handleScan(raw) }
            ui.postDelayed(this, 2500)
        }
    }

    private fun handleScan(raw: String?) {
        if (!alive || raw == null || raw == "null") return
        try {
            val inner = JSONTokener(raw).nextValue() as? String ?: return
            val arr = JSONArray(inner)
            for (i in 0 until arr.length()) {
                val pair = arr.optJSONArray(i) ?: continue
                val src = pair.optString(0, "")
                if (pair.optBoolean(1, false)) {
                    emeSeen = true
                    updateStatus()
                }
                // blob: URLs are in-memory players; their real source shows up as a network request instead.
                if (src.startsWith("http", ignoreCase = true) && Sniff.isPublicHttpUrl(src)) {
                    consider(src, Sniff.classify(src) ?: Sniff.Kind.FILE)
                }
            }
        } catch (e: Throwable) {
            // A page that returns something odd must never crash the finder.
        }
    }

    // ---------------------------------------------------------------- UI

    private fun addRow(url: String, label: String, verdict: Sniff.Verdict) {
        if (rows >= MAX_ROWS) return
        rows++
        val short = try {
            val u = URI(url)
            (u.host ?: "") + (u.path ?: "").takeLast(30)
        } catch (e: Exception) {
            url.take(40)
        }
        val b: Button
        when (verdict) {
            is Sniff.Verdict.Protected -> {
                protectedFound = true
                b = Ui.button(this, "DRM-protected: can't be downloaded\n$label · ${verdict.reason}", p.surfaceHigh, p.muted, 12, 52)
                Ui.setEnabled(b, false)
            }
            Sniff.Verdict.Clear -> {
                downloadable++
                b = Ui.button(this, "Download: $label\n$short", p.accent, p.onAccent, 12, 52)
                b.setOnClickListener {
                    DownloadService.start(this, url, mode, makeSession(url))
                    finish()
                }
            }
        }
        b.textSize = 13f
        list.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.bottomMargin = dp(6) })
        updateStatus()
    }

    private fun updateStatus() {
        status.text = when {
            downloadable > 0 -> "Found $downloadable downloadable video(s). Quality limit: " +
                (if (mode == 0) "audio only" else "${mode}p") + "."
            protectedFound || emeSeen ->
                "This video is DRM-protected (encrypted). Grab can't download it and doesn't try to bypass protection."
            drmUrlHint -> "Nothing downloadable yet. The page talks to a DRM service, so the video may be protected."
            else -> "Nothing found yet. Press play. Some sites hide or protect their videos, and Grab can't get those."
        }
    }

    override fun onBackPressed() {
        if (this::web.isInitialized && web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        alive = false
        ui.removeCallbacksAndMessages(null)
        io.shutdownNow()
        if (this::web.isInitialized) {
            (web.parent as? ViewGroup)?.removeView(web)
            web.stopLoading()
            web.destroy()
        }
        super.onDestroy()
    }
}
