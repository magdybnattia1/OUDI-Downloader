package com.oudi.downloader

import java.net.URI
import java.util.Locale

/**
 * Base URL of the OUDI server (server/ in this repo, deployed via
 * render.yaml). YouTube page links are inspected through this server
 * because it runs yt-dlp; the Cloudflare worker keeps handling Facebook
 * and direct-media links. If the Render service is renamed, update this
 * constant to the service's real HTTPS URL.
 */
internal const val YOUTUBE_SERVER_BASE_URL = "https://oudi-downloader-api-66a5f.containers.snapdeploy.app"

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

/**
 * True for YouTube *page* links a user pastes (watch, youtu.be, shorts,
 * live, music, embeds). These are accepted for inspection and routed to
 * the OUDI server. Raw googlevideo media URLs are YouTube URLs but not
 * page links: they are signed, IP-bound and short-lived, so they stay
 * rejected everywhere.
 */
internal fun isYouTubePageUrl(rawUrl: String): Boolean {
    val host = hostOf(rawUrl) ?: return false
    return host == "youtube.com" || host.endsWith(".youtube.com") ||
        host == "youtu.be" || host.endsWith(".youtu.be") ||
        host == "youtube-nocookie.com" || host.endsWith(".youtube-nocookie.com")
}

/**
 * True only for download URLs handed out by our own server's YouTube
 * route. The app downloads YouTube videos exclusively through the server
 * (which streams a file it extracted with yt-dlp), never from YouTube or
 * googlevideo directly.
 */
internal fun isServerDownloadTarget(rawUrl: String): Boolean {
    val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
    if (uri.scheme?.lowercase(Locale.ROOT) != "https") return false
    if (uri.rawUserInfo != null) return false
    val server = runCatching { URI(YOUTUBE_SERVER_BASE_URL) }.getOrNull() ?: return false
    val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
    val serverHost = server.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
    if (host != serverHost) return false
    val port = if (uri.port == -1) 443 else uri.port
    val serverPort = if (server.port == -1) 443 else server.port
    if (port != serverPort) return false
    return uri.path == "/api/youtube/download"
}

internal fun isAllowedDownloadTarget(rawUrl: String): Boolean {
    val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    if (scheme != "http" && scheme != "https") return false
    if (uri.rawUserInfo != null || uri.host.isNullOrBlank()) return false
    // YouTube page and googlevideo URLs are never direct download targets.
    // Server download URLs pass here naturally (their host is our server),
    // and isServerDownloadTarget() identifies them explicitly.
    return !isYouTubeUrl(rawUrl)
}


internal fun isAllowedRedirectTarget(rawUrl: String): Boolean {
    val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    return scheme == "https" && isAllowedDownloadTarget(rawUrl)
}
