package com.kabi.grab

import android.content.Context
import android.media.MediaMetadataRetriever
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.min

/** What is actually inside a downloaded file, read from the file itself (not from yt-dlp's metadata). */
data class MediaInfo(
    val width: Int,
    val height: Int,
    val hasVideo: Boolean,
    val hasAudio: Boolean,
    val via: String
) {
    /** Short side, the same measure the quality cap uses. */
    val res: Int get() = min(width, height)
    val size: String get() = "${width}x$height"
}

object Probe {

    /** ffprobe (bundled with the ffmpeg module) first; Android's own container parser as backup. */
    fun inspect(ctx: Context, file: File): MediaInfo? {
        val a = try { ffprobe(ctx, file) } catch (e: Throwable) { null }
        if (a != null) return a
        return try { retriever(file) } catch (e: Throwable) { null }
    }

    private fun ffprobe(ctx: Context, file: File): MediaInfo? {
        val bin = File(ctx.applicationInfo.nativeLibraryDir, "libffprobe.so")
        if (!bin.exists()) return null
        val libs = File(ctx.noBackupFilesDir, "youtubedl-android/packages/ffmpeg/usr/lib")
        val pb = ProcessBuilder(
            bin.absolutePath, "-v", "error", "-print_format", "json", "-show_streams", file.absolutePath
        )
        pb.environment()["LD_LIBRARY_PATH"] = libs.absolutePath
        pb.redirectErrorStream(false)
        val p = pb.start()
        // Drain stderr so the process can never block on a full pipe.
        Thread { try { p.errorStream.readBytes() } catch (e: Throwable) { /* ignore */ } }.start()
        val text = p.inputStream.bufferedReader().readText()
        if (!p.waitFor(20, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            return null
        }
        if (p.exitValue() != 0) return null
        val streams = JSONObject(text).optJSONArray("streams") ?: return null
        var w = 0
        var h = 0
        var video = false
        var audio = false
        for (i in 0 until streams.length()) {
            val s = streams.optJSONObject(i) ?: continue
            when (s.optString("codec_type")) {
                "video" -> {
                    // Cover art embedded in audio files is not a real video stream.
                    val pic = s.optJSONObject("disposition")?.optInt("attached_pic", 0) == 1
                    if (!pic && !video) {
                        video = true
                        w = s.optInt("width", 0)
                        h = s.optInt("height", 0)
                    }
                }
                "audio" -> audio = true
            }
        }
        return MediaInfo(w, h, video, audio, "ffprobe")
    }

    private fun retriever(file: File): MediaInfo? {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(file.absolutePath)
            val video = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
            val audio = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
            val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            return MediaInfo(w, h, video, audio, "MediaMetadataRetriever")
        } finally {
            try { r.release() } catch (e: Throwable) { /* ignore */ }
        }
    }
}
