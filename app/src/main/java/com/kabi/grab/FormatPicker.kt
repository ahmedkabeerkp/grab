package com.kabi.grab

import org.json.JSONObject
import kotlin.math.min

/** One entry of yt-dlp's "formats" list (only the fields we need). */
data class Fmt(
    val id: String,
    val ext: String?,
    val width: Int?,
    val height: Int?,
    val vcodec: String?,   // "none" = no video, null = unknown
    val acodec: String?,   // "none" = no audio, null = unknown
    val tbr: Double?,
    val abr: Double?,
    val protocol: String?,
    val drm: Boolean
) {
    val noVideo get() = vcodec == "none"
    val noAudio get() = acodec == "none"
    val isStoryboard get() = (noVideo && noAudio) || protocol == "mhtml" || ext == "mhtml"
    val audioOnly get() = noVideo && !noAudio
    val videoOnly get() = noAudio && !noVideo
    val hasVideo get() = !noVideo

    /**
     * "Resolution" used for the quality cap: the SHORT side, so 1280x720 and 720x1280 are both "720p".
     * Null when the source does not report its size.
     */
    val res: Int?
        get() = when {
            width != null && height != null -> min(width, height)
            height != null -> height
            else -> null
        }
}

/** What the picker decided. */
sealed class Pick {
    /**
     * @param selector value for yt-dlp -f
     * @param expected "1280x720" or null if the source does not report sizes
     * @param verifyCap the file must be verified against this cap after download (null = audio)
     * @param note optional hint shown to the user (e.g. "no separate audio stream")
     */
    data class Ok(
        val selector: String,
        val expected: String?,
        val verifyCap: Int?,
        val note: String? = null
    ) : Pick()

    enum class Kind { DRM, NO_FORMAT, NO_VIDEO }

    data class Fail(val kind: Kind, val message: String) : Pick()
}

/** Chooses yt-dlp format ids ourselves so the quality cap is enforced, not just hinted. */
object FormatPicker {

    private val SAFE_ID = Regex("^[A-Za-z0-9._=\\-]+$")

    /** Fallback when we cannot read the format list. Still has NO unrestricted "/b" tail. */
    fun legacySelector(cap: Int): String =
        "bv*[height<=$cap]+ba/b[height<=$cap]"

    fun pick(all: List<Fmt>, cap: Int): Pick {
        val usable = all.filter { !it.isStoryboard }
        val clear = usable.filter { !it.drm }
        if (usable.isNotEmpty() && clear.isEmpty()) {
            return Pick.Fail(Pick.Kind.DRM, DRM_MESSAGE)
        }

        // ---- audio only
        if (cap == 0) {
            if (clear.none { !it.noAudio }) {
                return Pick.Fail(Pick.Kind.NO_FORMAT, "This source has no audio to download.")
            }
            // -x strips any video that comes along; Probe verifies the result afterwards.
            return Pick.Ok("ba[ext=m4a]/ba/b", null, null)
        }

        // ---- video
        val videos = clear.filter { it.hasVideo }
        if (videos.isEmpty()) {
            return Pick.Fail(Pick.Kind.NO_VIDEO, "This source has no video stream. Try Audio only.")
        }
        val known = videos.filter { it.res != null }
        var candidates = known.filter { it.res!! <= cap }
        var unverified = false
        if (candidates.isEmpty()) {
            val unknown = videos.filter { it.res == null }
            if (unknown.isEmpty()) {
                val smallest = known.minOf { it.res!! }
                return Pick.Fail(
                    Pick.Kind.NO_FORMAT,
                    "No version at or below ${cap}p. The smallest available is ${smallest}p. " +
                        "Pick a higher quality."
                )
            }
            candidates = unknown
            unverified = true
        }

        val audios = clear.filter { it.audioOnly }
        val bestAudio = audios.sortedWith(audioOrder).firstOrNull()
        val bestVideoOnly = candidates.filter { it.videoOnly }.sortedWith(videoOrder).firstOrNull()
        val bestCombined = candidates.filter { !it.videoOnly }.sortedWith(videoOrder).firstOrNull()

        val usePair = bestVideoOnly != null && bestAudio != null &&
            (bestCombined == null || (bestVideoOnly.res ?: 0) >= (bestCombined.res ?: 0))

        val (chosen, selector, note) = when {
            usePair -> Triple(bestVideoOnly!!, "${bestVideoOnly.id}+${bestAudio!!.id}", null)
            bestCombined != null -> Triple(bestCombined, bestCombined.id, null)
            else -> Triple(bestVideoOnly!!, bestVideoOnly.id, "This source has no audio stream.")
        }

        val ids = selector.split('+')
        if (ids.any { !SAFE_ID.matches(it) }) {
            // Unusual id characters: let yt-dlp do the filtering instead (still capped, still verified).
            return Pick.Ok(legacySelector(cap), null, cap, "Used generic format filter.")
        }

        val expected = if (chosen.width != null && chosen.height != null) "${chosen.width}x${chosen.height}" else null
        return Pick.Ok(
            selector,
            expected,
            cap,
            note ?: if (unverified) "Source doesn't report its resolution; it will be checked after download." else null
        )
    }

    // Higher resolution first, then the codec that plays everywhere, then bitrate.
    private val videoOrder = compareByDescending<Fmt> { it.res ?: 0 }
        .thenBy { codecRank(it.vcodec) }
        .thenByDescending { it.tbr ?: 0.0 }

    // m4a (AAC) merges cleanly into mp4; otherwise highest bitrate wins.
    private val audioOrder = compareBy<Fmt> { if (it.ext == "m4a") 0 else 1 }
        .thenByDescending { it.abr ?: it.tbr ?: 0.0 }

    private fun codecRank(c: String?): Int {
        val v = c?.lowercase() ?: return 5
        return when {
            v.startsWith("avc") || v.startsWith("h264") -> 0
            v.startsWith("hev") || v.startsWith("hvc") || v.startsWith("h265") -> 1
            v.startsWith("vp09") || v.startsWith("vp9") -> 2
            v.startsWith("av01") || v.startsWith("av1") -> 3
            else -> 4
        }
    }

    const val DRM_MESSAGE =
        "This video is DRM-protected (encrypted). Grab can't download it and doesn't try to bypass protection."
}

/** Reads yt-dlp's `-J` output. Returns null when it has no usable format list. */
object InfoParser {
    fun parse(json: String): List<Fmt>? {
        val root = try {
            JSONObject(json.trim())
        } catch (e: Exception) {
            return null
        }
        val video = if (root.has("formats")) root
        else root.optJSONArray("entries")?.optJSONObject(0) ?: return null
        val arr = video.optJSONArray("formats") ?: return null
        val out = ArrayList<Fmt>()
        for (i in 0 until arr.length()) {
            val f = arr.optJSONObject(i) ?: continue
            val id = f.optString("format_id", "")
            if (id.isEmpty()) continue
            out.add(
                Fmt(
                    id = id,
                    ext = str(f, "ext"),
                    width = int(f, "width"),
                    height = int(f, "height"),
                    vcodec = str(f, "vcodec"),
                    acodec = str(f, "acodec"),
                    tbr = dbl(f, "tbr"),
                    abr = dbl(f, "abr"),
                    protocol = str(f, "protocol"),
                    drm = f.optBoolean("has_drm", false)
                )
            )
        }
        return if (out.isEmpty()) null else out
    }

    private fun str(o: JSONObject, k: String): String? = if (o.isNull(k)) null else o.optString(k).ifEmpty { null }
    private fun int(o: JSONObject, k: String): Int? = if (o.isNull(k)) null else o.optInt(k, 0).takeIf { it > 0 }
    private fun dbl(o: JSONObject, k: String): Double? = if (o.isNull(k)) null else o.optDouble(k).takeIf { !it.isNaN() }
}
