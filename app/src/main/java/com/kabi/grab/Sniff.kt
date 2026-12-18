package com.kabi.grab

import java.net.URI

/** Pure helpers for the WebView fallback: URL rules, media classification and DRM detection. */
object Sniff {

    enum class Kind(val label: String) { HLS("HLS stream"), DASH("DASH stream"), FILE("Video file") }

    /** Only public http(s) URLs. Blocks file:, content:, intent:, javascript:, localhost and private IPs. */
    fun isPublicHttpUrl(raw: String): Boolean {
        val u = try { URI(raw.trim()) } catch (e: Exception) { return false }
        val scheme = u.scheme?.lowercase() ?: return false
        if (scheme != "http" && scheme != "https") return false
        val host = u.host?.lowercase() ?: return false
        if (host == "localhost" || host.endsWith(".local") || host.endsWith(".internal")) return false
        if (host.contains(':')) return false // IPv6 literal: not worth the risk
        val ip = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$").matchEntire(host)
        if (ip != null) {
            val a = ip.groupValues[1].toInt()
            val b = ip.groupValues[2].toInt()
            if (a == 10 || a == 127 || a == 0 || a >= 224) return false
            if (a == 169 && b == 254) return false
            if (a == 172 && b in 16..31) return false
            if (a == 192 && b == 168) return false
            if (a == 100 && b in 64..127) return false
        }
        return true
    }

    /** Is this network request a video the user could download? Segments (.ts, .m4s) are ignored on purpose. */
    fun classify(url: String): Kind? {
        val path = try { URI(url).path?.lowercase() ?: "" } catch (e: Exception) { return null }
        return when {
            path.endsWith(".m3u8") -> Kind.HLS
            path.endsWith(".mpd") -> Kind.DASH
            path.endsWith(".mp4") || path.endsWith(".webm") || path.endsWith(".m4v") ||
                path.endsWith(".mov") || path.endsWith(".mkv") -> Kind.FILE
            else -> null
        }
    }

    sealed class Verdict {
        object Clear : Verdict()
        data class Protected(val reason: String) : Verdict()
    }

    private val DRM_UUIDS = mapOf(
        "edef8ba9-79d6-4ace-a3c8-27dcd51d21ed" to "Widevine",
        "9a04f079-9840-4286-ab92-e65be0885f95" to "PlayReady",
        "94ce86fb-07ff-4f43-adb8-93d2fa968ca2" to "FairPlay"
    )

    /** Looks inside a DASH (.mpd) or HLS (.m3u8) manifest for DRM signalling. Plain AES-128 HLS is not DRM. */
    fun inspectManifest(text: String): Verdict {
        val t = text.lowercase()
        if (t.contains("<mpd")) {
            if (t.contains("<contentprotection")) {
                val name = DRM_UUIDS.entries.firstOrNull { t.contains(it.key) }?.value
                return Verdict.Protected(
                    if (name != null) "$name encryption (DASH ContentProtection)" else "encrypted DASH (ContentProtection)"
                )
            }
            return Verdict.Clear
        }
        if (t.contains("#extm3u")) {
            for (line in t.lines()) {
                if (!line.startsWith("#ext-x-key") && !line.startsWith("#ext-x-session-key")) continue
                val keyformat = Regex("keyformat=\"([^\"]*)\"").find(line)?.groupValues?.get(1)
                val method = Regex("method=([a-z0-9\\-]+)").find(line)?.groupValues?.get(1)
                val name = DRM_UUIDS.entries.firstOrNull { keyformat?.contains(it.key) == true }?.value
                when {
                    name != null -> return Verdict.Protected("$name encryption (HLS key)")
                    keyformat != null && keyformat != "identity" ->
                        return Verdict.Protected("DRM key format \"$keyformat\" (HLS)")
                    method != null && method.startsWith("sample-aes") ->
                        return Verdict.Protected("sample-level encryption (HLS $method)")
                }
            }
        }
        return Verdict.Clear
    }

    /** A weak hint only (URL wording). Never used to block a download, only to explain a failure. */
    fun looksLikeDrmUrl(url: String): Boolean =
        Regex("widevine|playready|fairplay|[/.=_-]drm([/.?=_-]|$)", RegexOption.IGNORE_CASE).containsMatchIn(url)

    /** HLS master playlists list quality variants; media playlists are one fixed quality. */
    fun isHlsMaster(text: String): Boolean = text.contains("#EXT-X-STREAM-INF")

    /** First variant playlist address in a master playlist (keys usually live there, not in the master). */
    fun firstVariantUri(master: String): String? =
        master.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
}
