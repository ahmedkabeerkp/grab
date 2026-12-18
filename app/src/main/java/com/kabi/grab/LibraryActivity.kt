package com.kabi.grab

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.min

/** Everything downloaded by Grab. Files are private to the app; tap one to play it. */
class LibraryActivity : Activity() {

    private lateinit var p: Palette
    private lateinit var list: LinearLayout
    private lateinit var summary: TextView
    private val exec = Executors.newFixedThreadPool(2)
    private var alive = true

    private fun dp(v: Int): Int = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        p = Ui.palette(this)

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(16), dp(8), dp(16), 0)

        val header = LinearLayout(this)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        val back = Ui.iconButton(this, R.drawable.ic_back, p.text, "Back")
        back.setOnClickListener { finish() }
        header.addView(back, LinearLayout.LayoutParams(dp(44), dp(44)))
        val title = TextView(this)
        title.text = "Library"
        title.textSize = 26f
        title.typeface = Typeface.DEFAULT_BOLD
        title.setTextColor(p.text)
        val tl = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        tl.marginStart = dp(4)
        header.addView(title, tl)
        root.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        summary = TextView(this)
        summary.textSize = 13f
        summary.setTextColor(p.muted)
        val sl = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        sl.topMargin = dp(4)
        sl.bottomMargin = dp(12)
        sl.marginStart = dp(8)
        root.addView(summary, sl)

        list = LinearLayout(this)
        list.orientation = LinearLayout.VERTICAL
        list.setPadding(0, 0, 0, dp(24))
        val scroll = ScrollView(this)
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)
        Ui.styleWindow(this)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onDestroy() {
        alive = false
        exec.shutdownNow()
        super.onDestroy()
    }

    private fun refresh() {
        list.removeAllViews()
        val files = Library.list(this)
        if (files.isEmpty()) {
            summary.text = "Private to Grab. Not shown in Gallery or Files."
            val empty = TextView(this)
            empty.text = "Nothing here yet.\nVideos and audio you download will appear here."
            empty.textSize = 15f
            empty.gravity = Gravity.CENTER
            empty.setTextColor(p.muted)
            empty.setPadding(dp(16), dp(80), dp(16), 0)
            list.addView(empty)
            return
        }
        val total = files.sumOf { it.length() }
        summary.text = "${files.size} item(s) · ${Library.sizeText(total)} · private to Grab"
        for (f in files) {
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.bottomMargin = dp(10)
            list.addView(row(f), lp)
        }
    }

    private fun row(f: File): View {
        val audio = Library.isAudio(f)

        val card = LinearLayout(this)
        card.orientation = LinearLayout.HORIZONTAL
        card.setPadding(dp(10), dp(10), dp(10), dp(10))
        card.background = Ui.ripple(this, Ui.round(this, p.surface, 18), 18)
        card.setOnClickListener {
            startActivity(Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_PATH, f.absolutePath))
        }

        val thumbBox = FrameLayout(this)
        val thumb = ImageView(this)
        thumb.scaleType = if (audio) ImageView.ScaleType.CENTER else ImageView.ScaleType.CENTER_CROP
        thumb.background = Ui.round(this, p.surfaceHigh, 12)
        thumb.outlineProvider = ViewOutlineProvider.BACKGROUND
        thumb.clipToOutline = true
        if (audio) {
            thumb.setImageResource(R.drawable.ic_music)
            thumb.setColorFilter(p.accent)
        }
        thumbBox.addView(thumb, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        card.addView(thumbBox, LinearLayout.LayoutParams(dp(112), dp(64)))

        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        val cl = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        cl.marginStart = dp(12)
        card.addView(col, cl)

        val name = TextView(this)
        name.text = Library.displayName(f)
        name.textSize = 15f
        name.typeface = Ui.medium()
        name.setTextColor(p.text)
        name.maxLines = 2
        name.ellipsize = TextUtils.TruncateAt.END
        col.addView(name)

        val meta = TextView(this)
        meta.textSize = 12f
        meta.setTextColor(p.muted)
        meta.text = Library.sizeText(f.length())
        col.addView(meta, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.topMargin = dp(2) })

        val actions = LinearLayout(this)
        actions.orientation = LinearLayout.HORIZONTAL
        val export = action("Save to Downloads", p.accent)
        export.setOnClickListener { exportCopy(f) }
        val delete = action("Delete", p.danger)
        delete.setOnClickListener { confirmDelete(f) }
        actions.addView(export)
        actions.addView(delete)
        col.addView(actions, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.topMargin = dp(4) })

        loadMeta(f, thumb, meta, audio)
        return card
    }

    private fun action(text: String, color: Int): TextView {
        val t = TextView(this)
        t.text = text
        t.textSize = 13f
        t.typeface = Ui.medium()
        t.setTextColor(color)
        t.setPadding(0, dp(6), dp(16), dp(6))
        return t
    }

    /** Reads duration/size and a preview frame off the main thread. */
    private fun loadMeta(f: File, thumb: ImageView, meta: TextView, audio: Boolean) {
        thumb.tag = f.path
        exec.execute {
            var bmp: android.graphics.Bitmap? = null
            var info = Library.sizeText(f.length())
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(f.absolutePath)
                val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                val parts = ArrayList<String>()
                if (!audio && w > 0 && h > 0) parts.add("${min(w, h)}p")
                if (dur > 0) parts.add(Library.clock(dur))
                parts.add(Library.sizeText(f.length()))
                info = parts.joinToString(" · ")
                if (!audio) {
                    val tw = dp(112) * 2
                    val th = dp(64) * 2
                    bmp = r.getScaledFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, tw, th)
                        ?: r.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, tw, th)
                }
            } catch (e: Throwable) {
                // Unreadable file: the row still shows its size.
            } finally {
                try {
                    r.release()
                } catch (e: Throwable) {
                    // ignore
                }
            }
            runOnUiThread {
                if (alive && thumb.tag == f.path) {
                    if (bmp != null) thumb.setImageBitmap(bmp)
                    meta.text = info
                }
            }
        }
    }

    private fun exportCopy(f: File) {
        Toast.makeText(this, "Saving a copy to Downloads/Grab…", Toast.LENGTH_SHORT).show()
        exec.execute {
            val ok = try {
                Library.exportToDownloads(this, f)
            } catch (e: Throwable) {
                null
            }
            runOnUiThread {
                if (alive) {
                    Toast.makeText(
                        this,
                        if (ok != null) "Saved to Downloads/Grab" else "Couldn't save a copy",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun confirmDelete(f: File) {
        val theme = if (p.dark) AlertDialog.THEME_DEVICE_DEFAULT_DARK else AlertDialog.THEME_DEVICE_DEFAULT_LIGHT
        AlertDialog.Builder(this, theme)
            .setTitle("Delete this download?")
            .setMessage(Library.displayName(f))
            .setPositiveButton("Delete") { _, _ ->
                Library.delete(this, f)
                refresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
