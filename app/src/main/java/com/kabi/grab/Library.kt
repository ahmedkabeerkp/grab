package com.kabi.grab

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.File

/**
 * Grab's private library. Files live in the app's own storage (filesDir/library): they use phone
 * storage but are invisible to Gallery and file managers, and are removed if the app is uninstalled.
 */
object Library {

    private val AUDIO = setOf("m4a", "mp3", "opus", "ogg", "aac", "wav", "flac")

    fun dir(ctx: Context): File {
        val d = File(ctx.filesDir, "library")
        d.mkdirs()
        return d
    }

    fun list(ctx: Context): List<File> =
        dir(ctx).listFiles()
            ?.filter { it.isFile && !it.name.startsWith(".") }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()

    /** True only for files directly inside the library folder (guards against odd paths). */
    fun owns(ctx: Context, f: File): Boolean = try {
        f.canonicalFile.parentFile == dir(ctx).canonicalFile
    } catch (e: Exception) {
        false
    }

    /** Moves a finished download into the library, picking a free name. Returns the new file or null. */
    fun adopt(ctx: Context, f: File): File? {
        val d = dir(ctx)
        var target = File(d, f.name)
        var n = 1
        while (target.exists()) {
            target = File(d, "${f.nameWithoutExtension} ($n).${f.extension}")
            n++
        }
        val moved = f.renameTo(target) || try {
            f.copyTo(target)
            f.delete()
            true
        } catch (e: Throwable) {
            target.delete()
            false
        }
        if (!moved) return null
        target.setLastModified(System.currentTimeMillis())
        return target
    }

    fun delete(ctx: Context, f: File): Boolean = owns(ctx, f) && f.delete()

    fun isAudio(f: File): Boolean = f.extension.lowercase() in AUDIO

    fun displayName(f: File): String = f.nameWithoutExtension

    fun sizeText(bytes: Long): String = when {
        bytes >= 1L shl 30 -> String.format("%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1L shl 20 -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
        else -> String.format("%d KB", maxOf(1L, bytes / 1024))
    }

    fun clock(ms: Long): String {
        val s = ms / 1000
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, sec) else String.format("%d:%02d", m, sec)
    }

    /** Optional: copy a library file into the public Downloads/Grab folder. Returns the name or null. */
    fun exportToDownloads(ctx: Context, file: File): String? {
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase())
            ?: "application/octet-stream"
        val values = ContentValues()
        values.put(MediaStore.Downloads.DISPLAY_NAME, file.name)
        values.put(MediaStore.Downloads.MIME_TYPE, mime)
        values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Grab")
        values.put(MediaStore.Downloads.IS_PENDING, 1)

        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        try {
            val out = resolver.openOutputStream(uri) ?: throw IllegalStateException("Cannot open Downloads")
            out.use { o -> file.inputStream().use { i -> i.copyTo(o, 1 shl 20) } }
            val done = ContentValues()
            done.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, done, null, null)
        } catch (e: Throwable) {
            resolver.delete(uri, null, null)
            throw e
        }
        return file.name
    }
}
