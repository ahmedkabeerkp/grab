package com.kabi.grab

import android.Manifest
import android.app.Activity
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import com.yausername.youtubedl_android.YoutubeDL

class MainActivity : Activity() {

    private lateinit var urlInput: EditText
    private lateinit var quality: RadioGroup
    private lateinit var downloadBtn: Button
    private lateinit var cancelBtn: Button
    private lateinit var updateBtn: Button
    private lateinit var findBtn: Button
    private var findUrl: String? = null
    private var findMode = 720
    private lateinit var bar: ProgressBar
    private lateinit var status: TextView

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun lp(top: Int = 12): LinearLayout.LayoutParams {
        val p = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        p.topMargin = dp(top)
        return p
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(20), dp(20), dp(20), dp(20))

        val title = TextView(this)
        title.text = "Grab"
        title.textSize = 28f
        title.typeface = Typeface.DEFAULT_BOLD
        root.addView(title, lp(0))

        urlInput = EditText(this)
        urlInput.hint = "Paste a video link"
        urlInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        urlInput.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        root.addView(urlInput, lp(16))

        val pasteBtn = Button(this)
        pasteBtn.text = "Paste from clipboard"
        pasteBtn.setOnClickListener { pasteFromClipboard() }
        root.addView(pasteBtn, lp(4))

        quality = RadioGroup(this)
        quality.orientation = RadioGroup.HORIZONTAL
        val r360 = RadioButton(this)
        r360.text = "360p"
        r360.id = 360
        val r720 = RadioButton(this)
        r720.text = "720p"
        r720.id = 720
        val r1080 = RadioButton(this)
        r1080.text = "1080p"
        r1080.id = 1080
        val rAudio = RadioButton(this)
        rAudio.text = "Audio only"
        rAudio.id = 1
        quality.addView(r360)
        quality.addView(r720)
        quality.addView(r1080)
        quality.addView(rAudio)
        quality.check(720)
        root.addView(quality, lp(12))

        for (i in 0 until quality.childCount) (quality.getChildAt(i) as RadioButton).textSize = 14f

        downloadBtn = Button(this)
        downloadBtn.text = "Download"
        downloadBtn.setOnClickListener { startDownload() }
        root.addView(downloadBtn, lp(12))

        cancelBtn = Button(this)
        cancelBtn.text = "Cancel"
        cancelBtn.visibility = View.GONE
        cancelBtn.setOnClickListener { cancelDownload() }
        root.addView(cancelBtn, lp(4))

        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        bar.max = 100
        bar.visibility = View.INVISIBLE
        root.addView(bar, lp(16))

        status = TextView(this)
        status.textSize = 16f
        status.setTextIsSelectable(true)
        status.text = "Files are saved in Downloads/Grab."
        root.addView(status, lp(8))

        findBtn = Button(this)
        findBtn.text = "Open page and find video"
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
        root.addView(findBtn, lp(8))

        updateBtn = Button(this)
        updateBtn.text = "Update engine"
        updateBtn.setOnClickListener { updateEngine() }
        root.addView(updateBtn, lp(24))

        val scroll = ScrollView(this)
        scroll.addView(root)
        setContentView(scroll)

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }

        handleIntent(intent)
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
            status.text = "That doesn't look like a web link. It must start with http:// or https://"
            return
        }
        val mode = when (quality.checkedRadioButtonId) {
            360 -> 360
            720 -> 720
            1080 -> 1080
            else -> 0
        }
        try {
            DownloadService.start(this, url, mode)
            Bus.post(Bus.Status(Bus.RUNNING, -1f, "Starting…"))
        } catch (e: Exception) {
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
        downloadBtn.isEnabled = !busy
        updateBtn.isEnabled = !busy
        cancelBtn.visibility = if (downloading) View.VISIBLE else View.GONE
        bar.visibility = if (busy) View.VISIBLE else View.INVISIBLE
        bar.isIndeterminate = busy && s.progress < 0f
        if (s.progress >= 0f) bar.progress = s.progress.toInt()
        if (s.text.isNotEmpty()) status.text = s.text
        if (s.state == Bus.NEEDS_WEBVIEW) {
            findUrl = s.pageUrl
            findMode = s.mode
            findBtn.visibility = View.VISIBLE
        } else if (s.state == Bus.RUNNING) {
            findBtn.visibility = View.GONE
        }
    }
}
