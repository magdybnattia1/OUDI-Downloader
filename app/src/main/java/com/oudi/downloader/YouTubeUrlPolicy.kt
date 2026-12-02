package com.oudi.downloader

import java.net.URI
import java.util.Locale

private fun hostOf(rawUrl: String): String? {
    val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    if (scheme != "http" && scheme != "https") return null
    return uri.host?.lowercase(Locale.ROOT)?.trimEnd('.')
}

internal fun isYouTubeUrl(rawUrl: String): Boolean {
    val host = hostOf(rawUrl) ?: return false
    return host == "youtube.com" || host.endsWith(".youtube.com") ||
        host == "youtu.be" || host.endsWith(".youtu.be") ||
        host == "youtube-nocookie.com" || host.endsWith(".youtube-nocookie.com") ||
        host == "googlevideo.com" || host.endsWith(".googlevideo.com")
}

internal fun isAllowedDownloadTarget(rawUrl: String): Boolean {
    val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    if (scheme != "http" && scheme != "https") return false
    if (uri.rawUserInfo != null || uri.host.isNullOrBlank()) return false
    // YouTube pages and googlevideo media URLs are never file download targets.
    return !isYouTubeUrl(rawUrl)
}

internal fun isAllowedRedirectTarget(rawUrl: String): Boolean {
    val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    return scheme == "https" && isAllowedDownloadTarget(rawUrl)
}
