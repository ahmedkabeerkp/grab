package com.kabi.grab

import android.Manifest
import android.app.Activity
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import com.yausername.youtubedl_android.YoutubeDL

class MainActivity : Activity() {

    private lateinit var p: Palette
    private lateinit var urlInput: EditText
    private lateinit var downloadBtn: Button
    private lateinit var cancelBtn: Button
    private lateinit var findBtn: Button
    private lateinit var playBtn: Button
    private lateinit var updateBtn: TextView
    private lateinit var bar: ProgressBar
    private lateinit var status: TextView
    private val chips = LinkedHashMap<Int, TextView>()

    private var mode = 720
    private var findUrl: String? = null
    private var findMode = 720
    private var playPath: String? = null

    private fun dp(v: Int): Int = Ui.dp(this, v)

    private fun lp(top: Int = 12): LinearLayout.LayoutParams {
        val l = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        l.topMargin = dp(top)
        return l
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        p = Ui.palette(this)
        mode = Ui.lastMode(this)

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(20), dp(12), dp(20), dp(28))

        // ---- one header: name on the left, library + day/night on the right
        val header = LinearLayout(this)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        val title = TextView(this)
        title.text = "Grab"
        title.textSize = 32f
        title.typeface = Typeface.DEFAULT_BOLD
        title.setTextColor(p.text)
        header.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val libBtn = Ui.iconButton(this, R.drawable.ic_library, p.text, "Library")
        libBtn.setOnClickListener { startActivity(Intent(this, LibraryActivity::class.java)) }
        header.addView(libBtn, LinearLayout.LayoutParams(dp(44), dp(44)))
        val themeBtn = Ui.iconButton(
            this, if (p.dark) R.drawable.ic_sun else R.drawable.ic_moon, p.text,
            if (p.dark) "Switch to day mode" else "Switch to night mode"
        )
        themeBtn.setOnClickListener {
            Ui.toggleTheme(this)
            recreate()
        }
        header.addView(themeBtn, LinearLayout.LayoutParams(dp(44), dp(44)))
        root.addView(header, lp(0))

        // ---- main card
        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(dp(16), dp(16), dp(16), dp(16))
        card.background = Ui.round(this, p.surface, 24)
        root.addView(card, lp(16))

        urlInput = EditText(this)
        urlInput.hint = "Paste a video link"
        urlInput.setHintTextColor(p.muted)
        urlInput.setTextColor(p.text)
        urlInput.textSize = 16f
        urlInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        urlInput.setSingleLine(true)
        urlInput.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        urlInput.setPadding(dp(14), dp(14), dp(14), dp(14))
        urlInput.background = Ui.round(this, p.surfaceHigh, 14)
        card.addView(urlInput, lp(0))
        savedInstanceState?.getString("url")?.let { urlInput.setText(it) }

        val pasteBtn = Ui.button(this, "Paste from clipboard", p.surfaceHigh, p.text, 14, 46)
        pasteBtn.setOnClickListener { pasteFromClipboard() }
        card.addView(pasteBtn, lp(10))

        val qLabel = TextView(this)
        qLabel.text = "Quality"
        qLabel.textSize = 13f
        qLabel.setTextColor(p.muted)
        card.addView(qLabel, lp(18))

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        val modes = listOf(360 to "360p", 720 to "720p", 1080 to "1080p", 0 to "Audio only")
        for ((i, pair) in modes.withIndex()) {
            val chip = TextView(this)
            chip.text = pair.second
            chip.gravity = Gravity.CENTER
            chip.textSize = 14f
            chip.typeface = Ui.medium()
            chip.maxLines = 1
            chip.setOnClickListener { select(pair.first) }
            val cl = LinearLayout.LayoutParams(0, dp(44), if (pair.first == 0) 1.5f else 1f)
            cl.marginEnd = if (i == modes.size - 1) 0 else dp(8)
            row.addView(chip, cl)
            chips[pair.first] = chip
        }
        card.addView(row, lp(8))
        select(mode)

        downloadBtn = Ui.button(this, "Download", p.accent, p.onAccent)
        downloadBtn.setOnClickListener { startDownload() }
        card.addView(downloadBtn, lp(18))

        cancelBtn = Ui.button(this, "Cancel", p.surfaceHigh, p.danger, 16, 46)
        cancelBtn.visibility = View.GONE
        cancelBtn.setOnClickListener { cancelDownload() }
        card.addView(cancelBtn, lp(8))

        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        bar.max = 100
        bar.progressTintList = ColorStateList.valueOf(p.accent)
        bar.progressBackgroundTintList = ColorStateList.valueOf(p.surfaceHigh)
        bar.indeterminateTintList = ColorStateList.valueOf(p.accent)
        bar.visibility = View.GONE
        card.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6)).also { it.topMargin = dp(16) })

        status = TextView(this)
        status.textSize = 15f
        status.setLineSpacing(0f, 1.15f)
        status.setTextColor(p.muted)
        status.setTextIsSelectable(true)
        status.text = "Downloads are kept inside Grab, private from Gallery and Files."
        card.addView(status, lp(14))

        playBtn = Ui.button(this, "Play now", p.accent, p.onAccent, 14, 46)
        playBtn.visibility = View.GONE
        playBtn.setOnClickListener {
            val path = playPath
            if (path != null) {
                startActivity(Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_PATH, path))
            }
        }
        card.addView(playBtn, lp(12))

        findBtn = Ui.button(this, "Open page and find video", p.accent, p.onAccent, 14, 46)
        findBtn.visibility = View.GONE
        findBtn.setOnClickListener {
            val u = findUrl
            if (u != null) {
                startActivity(
                    Intent(this, SniffActivity::class.java)
                        .putExtra(SniffActivity.EXTRA_PAGE, u)
                        .putExtra(SniffActivity.EXTRA_MODE, findMode)
                )
            }
        }
        card.addView(findBtn, lp(12))

        updateBtn = TextView(this)
        updateBtn.text = "Update engine"
        updateBtn.textSize = 14f
        updateBtn.typeface = Ui.medium()
        updateBtn.gravity = Gravity.CENTER
        updateBtn.setTextColor(p.accent)
        updateBtn.setPadding(dp(12), dp(14), dp(12), dp(14))
        updateBtn.setOnClickListener { if (updateBtn.isEnabled) updateEngine() }
        root.addView(updateBtn, lp(12))

        val scroll = ScrollView(this)
        scroll.isFillViewport = true
        scroll.addView(root)
        setContentView(scroll)
        Ui.styleWindow(this)

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }

        handleIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("url", urlInput.text.toString())
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        Bus.listener = { s -> render(s) }
        render(Bus.last)
    }

    override fun onPause() {
        super.onPause()
        Bus.listener = null
    }

    // ---------------------------------------------------------------- actions

    private fun select(m: Int) {
        mode = m
        Ui.saveMode(this, m)
        for ((k, chip) in chips) {
            val on = k == m
            chip.background = Ui.round(this, if (on) p.accent else p.surfaceHigh, 12)
            chip.setTextColor(if (on) p.onAccent else p.muted)
        }
    }

    private fun handleIntent(i: Intent?) {
        if (i == null) return
        if (i.action == Intent.ACTION_SEND && i.type == "text/plain") {
            val text = i.getStringExtra(Intent.EXTRA_TEXT) ?: return
            urlInput.setText(extractUrl(text) ?: text)
        }
    }

    private fun pasteFromClipboard() {
        val cm = getSystemService(ClipboardManager::class.java)
        val clip = cm.primaryClip
        if (clip != null && clip.itemCount > 0) {
            val t = clip.getItemAt(0).coerceToText(this)?.toString()
            if (t != null) urlInput.setText(extractUrl(t) ?: t)
        }
    }

    /** Only plain http(s) links are accepted. Anything else (file://, options, junk) is rejected. */
    private fun extractUrl(raw: String): String? {
        val m = Regex("https?://\\S+", RegexOption.IGNORE_CASE).find(raw.trim()) ?: return null
        return m.value
    }

    private fun startDownload() {
        val url = extractUrl(urlInput.text.toString())
        if (url == null) {
            status.setTextColor(p.danger)
            status.text = "That doesn't look like a web link. It must start with http:// or https://"
            return
        }
        try {
            DownloadService.start(this, url, mode)
            Bus.post(Bus.Status(Bus.RUNNING, -1f, "Starting…"))
        } catch (e: Exception) {
            status.setTextColor(p.danger)
            status.text = "Couldn't start the download: ${e.message}"
        }
    }

    private fun cancelDownload() {
        startService(Intent(this, DownloadService::class.java).setAction(DownloadService.ACTION_CANCEL))
    }

    private fun updateEngine() {
        Bus.post(Bus.Status(Bus.UPDATING, -1f, "Updating engine…"))
        Thread {
            val msg = try {
                if (!Engine.ensureReady(applicationContext)) {
                    "Engine failed to start: ${Engine.initError}"
                } else {
                    val r = YoutubeDL.getInstance()
                        .updateYoutubeDL(applicationContext, YoutubeDL.UpdateChannel.STABLE)
                    if (r == YoutubeDL.UpdateStatus.DONE) "Engine updated." else "Engine is already up to date."
                }
            } catch (e: Throwable) {
                "Update failed: ${e.message}"
            }
            Bus.post(Bus.Status(Bus.IDLE, -1f, msg))
        }.start()
    }

    // ---------------------------------------------------------------- UI state

    private fun render(s: Bus.Status) {
        val downloading = s.state == Bus.RUNNING
        val busy = downloading || s.state == Bus.UPDATING
        Ui.setEnabled(downloadBtn, !busy)
        Ui.setEnabled(updateBtn, !busy)
        cancelBtn.visibility = if (downloading) View.VISIBLE else View.GONE
        bar.visibility = if (busy) View.VISIBLE else View.GONE
        bar.isIndeterminate = busy && s.progress < 0f
        if (s.progress >= 0f) bar.progress = s.progress.toInt()
        if (s.text.isNotEmpty()) status.text = s.text
        status.setTextColor(
            when (s.state) {
                Bus.ERROR -> p.danger
                Bus.DONE -> p.success
                else -> p.muted
            }
        )
        playPath = if (s.state == Bus.DONE) s.path else null
        playBtn.visibility = if (playPath != null) View.VISIBLE else View.GONE
        if (s.state == Bus.NEEDS_WEBVIEW) {
            findUrl = s.pageUrl
            findMode = s.mode
            findBtn.visibility = View.VISIBLE
        } else {
            findBtn.visibility = View.GONE
        }
    }
}
