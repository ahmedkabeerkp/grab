package com.kabi.grab

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.View
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView

class Palette(
    val dark: Boolean,
    val bg: Int,
    val surface: Int,
    val surfaceHigh: Int,
    val text: Int,
    val muted: Int,
    val accent: Int,
    val onAccent: Int,
    val danger: Int,
    val success: Int
)

/** Colours and small view helpers. The whole UI is built in code, so the theme lives here. */
object Ui {

    private const val PREFS = "grab_ui"
    private const val KEY_THEME = "theme" // 0 = follow system (first run), 1 = day, 2 = night
    private const val KEY_MODE = "mode"

    private val LIGHT = Palette(
        dark = false,
        bg = Color.parseColor("#F4F5FA"),
        surface = Color.parseColor("#FFFFFF"),
        surfaceHigh = Color.parseColor("#E9EBF5"),
        text = Color.parseColor("#14151C"),
        muted = Color.parseColor("#626779"),
        accent = Color.parseColor("#5B3FE0"),
        onAccent = Color.WHITE,
        danger = Color.parseColor("#D93C3C"),
        success = Color.parseColor("#1E9E5A")
    )

    private val DARK = Palette(
        dark = true,
        bg = Color.parseColor("#0D0E13"),
        surface = Color.parseColor("#171923"),
        surfaceHigh = Color.parseColor("#222536"),
        text = Color.parseColor("#ECEEF6"),
        muted = Color.parseColor("#9AA0B4"),
        accent = Color.parseColor("#7C5CFF"),
        onAccent = Color.WHITE,
        danger = Color.parseColor("#FF6B6B"),
        success = Color.parseColor("#4ADE80")
    )

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isDark(c: Context): Boolean = when (prefs(c).getInt(KEY_THEME, 0)) {
        1 -> false
        2 -> true
        else -> (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
    }

    fun palette(c: Context): Palette = if (isDark(c)) DARK else LIGHT

    /** Flips between day and night. The caller recreates its activity afterwards. */
    fun toggleTheme(c: Context) {
        prefs(c).edit().putInt(KEY_THEME, if (isDark(c)) 1 else 2).apply()
    }

    fun lastMode(c: Context): Int {
        val m = prefs(c).getInt(KEY_MODE, 720)
        return if (m == 0 || m == 360 || m == 720 || m == 1080) m else 720
    }

    fun saveMode(c: Context, m: Int) {
        prefs(c).edit().putInt(KEY_MODE, m).apply()
    }

    fun dp(c: Context, v: Int): Int = (v * c.resources.displayMetrics.density + 0.5f).toInt()

    fun round(c: Context, color: Int, radiusDp: Int): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(color)
        g.cornerRadius = dp(c, radiusDp).toFloat()
        return g
    }

    fun ripple(c: Context, content: Drawable, radiusDp: Int): Drawable {
        val mask = GradientDrawable()
        mask.setColor(Color.WHITE)
        mask.cornerRadius = dp(c, radiusDp).toFloat()
        return RippleDrawable(ColorStateList.valueOf(Color.parseColor("#33808080")), content, mask)
    }

    fun medium(): Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    fun button(c: Context, text: String, bg: Int, fg: Int, radiusDp: Int = 16, heightDp: Int = 52): Button {
        val b = Button(c)
        b.text = text
        b.isAllCaps = false
        b.stateListAnimator = null
        b.setTextColor(fg)
        b.textSize = 16f
        b.typeface = medium()
        b.minHeight = dp(c, heightDp)
        b.minimumHeight = dp(c, heightDp)
        b.setPadding(dp(c, 16), 0, dp(c, 16), 0)
        b.background = ripple(c, round(c, bg, radiusDp), radiusDp)
        return b
    }

    fun iconButton(c: Context, res: Int, tint: Int, description: String): ImageButton {
        val b = ImageButton(c)
        b.setImageResource(res)
        b.setColorFilter(tint)
        b.scaleType = ImageView.ScaleType.CENTER_INSIDE
        b.contentDescription = description
        val pad = dp(c, 10)
        b.setPadding(pad, pad, pad, pad)
        b.background = ripple(c, round(c, Color.TRANSPARENT, 22), 22)
        return b
    }

    fun setEnabled(v: View, on: Boolean) {
        v.isEnabled = on
        v.alpha = if (on) 1f else 0.4f
    }

    /** Paints window background and system-bar colours/icons for the current theme. Call after setContentView. */
    fun styleWindow(a: Activity, bar: Int = palette(a).bg, darkBars: Boolean = palette(a).dark) {
        a.window.statusBarColor = bar
        a.window.navigationBarColor = bar
        a.window.decorView.setBackgroundColor(bar)
        if (Build.VERSION.SDK_INT >= 30) {
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            a.window.insetsController?.setSystemBarsAppearance(if (darkBars) 0 else mask, mask)
        } else {
            @Suppress("DEPRECATION")
            run {
                val light = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                val f = a.window.decorView.systemUiVisibility
                a.window.decorView.systemUiVisibility = if (darkBars) f and light.inv() else f or light
            }
        }
    }
}
