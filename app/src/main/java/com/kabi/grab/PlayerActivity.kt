package com.kabi.grab

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.VideoView
import java.io.File

/** Plays a file from Grab's private library: play/pause, seek bar, ±10 s, mute, delete. */
class PlayerActivity : Activity() {

    companion object {
        const val EXTRA_PATH = "path"
    }

    private lateinit var file: File
    private lateinit var video: VideoView
    private lateinit var seek: SeekBar
    private lateinit var playBtn: ImageButton
    private lateinit var muteBtn: ImageButton
    private lateinit var cur: TextView
    private lateinit var total: TextView
    private lateinit var topBar: View
    private lateinit var bottomBar: View
    private lateinit var errorText: TextView

    private var player: MediaPlayer? = null
    private var muted = false
    private var userSeeking = false
    private val ui = Handler(Looper.getMainLooper())

    private fun dp(v: Int): Int = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val f = intent.getStringExtra(EXTRA_PATH)?.let { File(it) }
        if (f == null || !f.exists() || !Library.owns(this, f)) {
            finish()
            return
        }
        file = f
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)

        video = VideoView(this)
        root.addView(video, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))

        if (Library.isAudio(file)) {
            val note = ImageView(this)
            note.setImageResource(R.drawable.ic_music)
            note.setColorFilter(Color.argb(150, 255, 255, 255))
            root.addView(note, FrameLayout.LayoutParams(dp(96), dp(96), Gravity.CENTER))
        }

        errorText = TextView(this)
        errorText.text = "Can't play this file."
        errorText.setTextColor(Color.WHITE)
        errorText.textSize = 16f
        errorText.visibility = View.GONE
        root.addView(errorText, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        // ---- top bar: back, title, delete
        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL
        top.setPadding(dp(8), dp(8), dp(8), dp(24))
        top.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.argb(190, 0, 0, 0), Color.TRANSPARENT))
        val back = Ui.iconButton(this, R.drawable.ic_back, Color.WHITE, "Back")
        back.setOnClickListener { finish() }
        top.addView(back, LinearLayout.LayoutParams(dp(44), dp(44)))
        val title = TextView(this)
        title.text = Library.displayName(file)
        title.setTextColor(Color.WHITE)
        title.textSize = 16f
        title.maxLines = 1
        title.ellipsize = TextUtils.TruncateAt.END
        top.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).also { it.marginStart = dp(4) })
        val del = Ui.iconButton(this, R.drawable.ic_delete, Color.WHITE, "Delete")
        del.setOnClickListener { confirmDelete() }
        top.addView(del, LinearLayout.LayoutParams(dp(44), dp(44)))
        root.addView(top, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        topBar = top

        // ---- bottom bar: seek row + button row
        val bottom = LinearLayout(this)
        bottom.orientation = LinearLayout.VERTICAL
        bottom.setPadding(dp(16), dp(28), dp(16), dp(10))
        bottom.background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(Color.argb(200, 0, 0, 0), Color.TRANSPARENT))

        val seekRow = LinearLayout(this)
        seekRow.orientation = LinearLayout.HORIZONTAL
        seekRow.gravity = Gravity.CENTER_VERTICAL
        cur = clockText()
        total = clockText()
        seek = SeekBar(this)
        seek.max = 1000
        seek.progressTintList = ColorStateList.valueOf(Color.WHITE)
        seek.thumbTintList = ColorStateList.valueOf(Color.WHITE)
        seek.progressBackgroundTintList = ColorStateList.valueOf(Color.argb(90, 255, 255, 255))
        seekRow.addView(cur, LinearLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.WRAP_CONTENT))
        seekRow.addView(seek, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        seekRow.addView(total, LinearLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.WRAP_CONTENT))
        bottom.addView(seekRow)

        val btnRow = LinearLayout(this)
        btnRow.orientation = LinearLayout.HORIZONTAL
        btnRow.gravity = Gravity.CENTER
        muteBtn = Ui.iconButton(this, R.drawable.ic_volume, Color.WHITE, "Mute")
        muteBtn.setOnClickListener { toggleMute() }
        val rew = Ui.iconButton(this, R.drawable.ic_replay, Color.WHITE, "Back 10 seconds")
        rew.setOnClickListener { skip(-10_000) }
        playBtn = Ui.iconButton(this, R.drawable.ic_play, Color.WHITE, "Play or pause")
        playBtn.setOnClickListener { togglePlay() }
        val fwd = Ui.iconButton(this, R.drawable.ic_forward, Color.WHITE, "Forward 10 seconds")
        fwd.setOnClickListener { skip(10_000) }
        val gap = LinearLayout.LayoutParams(dp(48), dp(48))
        gap.marginStart = dp(12)
        gap.marginEnd = dp(12)
        btnRow.addView(muteBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        btnRow.addView(rew, gap)
        btnRow.addView(playBtn, LinearLayout.LayoutParams(dp(64), dp(64)))
        btnRow.addView(fwd, gap)
        // Invisible spacer so the play button stays centred against the mute button on the left.
        val spacer = View(this)
        btnRow.addView(spacer, LinearLayout.LayoutParams(dp(48), dp(48)))
        bottom.addView(btnRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(bottom, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        bottomBar = bottom

        // ---- gestures: tap = show/hide controls, double-tap left/right = -10 s / +10 s
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                setControls(!bottomBar.isShown)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                skip(if (e.x < root.width / 2f) -10_000 else 10_000)
                return true
            }
        })
        root.setOnTouchListener { _, ev ->
            gd.onTouchEvent(ev)
            true
        }

        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) cur.text = fmt(progress)
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {
                userSeeking = true
                ui.removeCallbacks(autoHide)
            }

            override fun onStopTrackingTouch(sb: SeekBar?) {
                video.seekTo(seek.progress)
                userSeeking = false
                kick()
            }
        })

        video.setOnPreparedListener { mp ->
            player = mp
            applyVolume()
            val d = mp.duration
            seek.max = if (d > 0) d else 1000
            total.text = fmt(d)
            video.start()
            kick()
        }
        video.setOnCompletionListener {
            seek.progress = seek.max
            setControls(true)
        }
        video.setOnErrorListener { _, _, _ ->
            errorText.visibility = View.VISIBLE
            setControls(true)
            true
        }
        video.setVideoURI(Uri.fromFile(file))

        setContentView(root)
        Ui.styleWindow(this, Color.BLACK, true)
        applyBars()
        ui.post(tick)
    }

    // ---------------------------------------------------------------- controls

    private fun clockText(): TextView {
        val t = TextView(this)
        t.text = "0:00"
        t.setTextColor(Color.WHITE)
        t.textSize = 12f
        t.gravity = Gravity.CENTER
        return t
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!userSeeking) {
                val pos = video.currentPosition
                seek.progress = pos
                cur.text = fmt(pos)
            }
            playBtn.setImageResource(if (video.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
            ui.postDelayed(this, 400)
        }
    }

    private val autoHide = Runnable {
        if (video.isPlaying && !userSeeking) setControls(false)
    }

    private fun kick() {
        ui.removeCallbacks(autoHide)
        ui.postDelayed(autoHide, 3000)
    }

    private fun setControls(show: Boolean) {
        val v = if (show) View.VISIBLE else View.GONE
        topBar.visibility = v
        bottomBar.visibility = v
        if (show) kick()
    }

    private fun togglePlay() {
        if (video.isPlaying) {
            video.pause()
        } else {
            if (seek.progress >= seek.max - 500) video.seekTo(0)
            video.start()
        }
        kick()
    }

    private fun skip(deltaMs: Int) {
        val dur = video.duration
        if (dur <= 0) return
        val target = (video.currentPosition + deltaMs).coerceIn(0, dur)
        video.seekTo(target)
        seek.progress = target
        cur.text = fmt(target)
        kick()
    }

    private fun toggleMute() {
        muted = !muted
        applyVolume()
        kick()
    }

    private fun applyVolume() {
        val v = if (muted) 0f else 1f
        player?.setVolume(v, v)
        muteBtn.setImageResource(if (muted) R.drawable.ic_mute else R.drawable.ic_volume)
        muteBtn.contentDescription = if (muted) "Unmute" else "Mute"
    }

    private fun confirmDelete() {
        ui.removeCallbacks(autoHide)
        AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle("Delete this download?")
            .setMessage(Library.displayName(file))
            .setPositiveButton("Delete") { _, _ ->
                video.stopPlayback()
                Library.delete(this, file)
                finish()
            }
            .setNegativeButton("Cancel") { _, _ -> kick() }
            .show()
    }

    private fun fmt(ms: Int): String = Library.clock(ms.toLong())

    // ---------------------------------------------------------------- lifecycle

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyBars()
    }

    /** Landscape hides the status bar so the picture gets the whole screen. */
    private fun applyBars() {
        if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        }
    }

    override fun onPause() {
        super.onPause()
        if (this::video.isInitialized) video.pause()
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        if (this::video.isInitialized) video.stopPlayback()
        super.onDestroy()
    }
}
