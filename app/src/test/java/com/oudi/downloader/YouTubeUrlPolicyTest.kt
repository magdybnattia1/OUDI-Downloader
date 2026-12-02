package com.oudi.downloader

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeUrlPolicyTest {
    @Test
    fun recognizesYouTubeDomainsAndSubdomains() {
        listOf(
            "https://youtube.com/watch?v=abc",
            "https://www.youtube.com/watch?v=abc",
            "https://m.youtube.com/watch?v=abc",
            "https://youtu.be/abc",
            "https://www.youtu.be/abc",
            "https://youtu.be./abc",
            "https://youtube.com./watch?v=abc",
            "https://youtube-nocookie.com/embed/abc",
            "https://www.youtube-nocookie.com/embed/abc"
        ).forEach { assertTrue("Expected YouTube URL: $it", isYouTubeUrl(it)) }
    }

    @Test
    fun rejectsLookalikeDomainsAndNonWebSchemes() {
        listOf(
            "https://youtube.com.evil.example/video.mp4",
            "https://youtu.be.evil.example/abc",
            "https://notyoutube.com/video.mp4",
            "https://example.com/youtube.com/video.mp4",
            "ftp://youtube.com/video.mp4",
            "youtube.com/watch?v=abc",
            "",
            "https://"
        ).forEach { assertFalse("Must not classify as YouTube: $it", isYouTubeUrl(it)) }
    }

    
    @Test
    fun rejectsUrlsWithEmbeddedCredentialsOrMissingHosts() {
        listOf(
            "https://user:password@cdn.example/video.mp4",
            "https://user%40name:password@cdn.example/video.mp4",
            "https://@cdn.example/video.mp4",
            "https:///video.mp4",
            "http:///cdn.example/video.mp4"
        ).forEach { assertFalse("Must reject credentials or a missing host: $it", isAllowedDownloadTarget(it)) }

        assertTrue(isAllowedDownloadTarget("https://cdn.example/video.mp4?token=user@domain"))
    }

    @Test
    fun rejectsYouTubeMediaCdnAndUnsafeRedirectTargets() {
        listOf(
            "https://rr1---sn-example.googlevideo.com/videoplayback",
            "https://googlevideo.com/videoplayback",
            "https://m.youtube.com/watch?v=abc"
        ).forEach {
            assertTrue("Expected YouTube media URL: $it", isYouTubeUrl(it))
            assertFalse("YouTube media must not be a download target: $it", isAllowedDownloadTarget(it))
            assertFalse("YouTube media must not be a redirect target: $it", isAllowedRedirectTarget(it))
        }

        listOf(
            "http://cdn.example/video.mp4",
            "https://user:password@cdn.example/video.mp4",
            "https://youtube.com/watch?v=abc",
            "https://cdn.example/video.mp4"
        ).take(3).forEach {
            assertFalse("Unsafe redirect must be rejected: $it", isAllowedRedirectTarget(it))
        }

        assertTrue(isAllowedRedirectTarget("https://cdn.example/video.mp4"))
    }

    @Test
    fun recognizesYouTubePageLinksForServerInspection() {
        listOf(
            "https://www.youtube.com/watch?v=abc12345678",
            "https://youtube.com/shorts/abc12345678",
            "https://www.youtube.com/live/abc12345678",
            "https://music.youtube.com/watch?v=abc12345678",
            "https://youtu.be/abc12345678",
            "https://www.youtube-nocookie.com/embed/abc12345678"
        ).forEach { assertTrue("Expected YouTube page URL: $it", isYouTubePageUrl(it)) }

        // Raw media CDN links are YouTube URLs but not page links.
        listOf(
            "https://rr1---sn-example.googlevideo.com/videoplayback",
            "https://googlevideo.com/videoplayback",
            "https://cdn.example/video.mp4",
            "https://youtube.com.evil.example/watch?v=abc"
        ).forEach { assertFalse("Must not be a YouTube page URL: $it", isYouTubePageUrl(it)) }
    }

    @Test
    fun acceptsOnlyOurServerDownloadRouteAsYouTubeTarget() {
        val serverUrl = "$YOUTUBE_SERVER_BASE_URL/api/youtube/download?id=abc12345678&format=yt-720p"
        assertTrue(isServerDownloadTarget(serverUrl))
        assertTrue("Server download URLs must be allowed targets", isAllowedDownloadTarget(serverUrl))

        listOf(
            // Lookalike hosts, wrong paths, credentials and plain HTTP are rejected.
            "https://oudi-downloader-api.onrender.com.evil.example/api/youtube/download?id=abc12345678&format=yt-720p",
            "https://user:password@oudi-downloader-api.onrender.com/api/youtube/download?id=abc12345678&format=yt-720p",
            "http://oudi-downloader-api.onrender.com/api/youtube/download?id=abc12345678&format=yt-720p",
            "https://oudi-downloader-api.onrender.com/api/inspect?url=x",
            "https://example.com/api/youtube/download?id=abc12345678&format=yt-720p"
        ).forEach { assertFalse("Must not be a server download target: $it", isServerDownloadTarget(it)) }
    }

    @Test
    fun rejectsYouTubeOrNonHttpFormatTargetsEvenWhenReturnedByApi() {
        listOf(
            "https://youtube.com/watch?v=abc",
            "https://www.youtu.be/abc",
            "https://youtube.com./watch?v=abc",
            "ftp://cdn.example/video.mp4",
            "file:///sdcard/video.mp4",
            "javascript:alert(1)",
            "not a URL"
        ).forEach { assertFalse("Must not be a download target: $it", isAllowedDownloadTarget(it)) }

        listOf(
            "https://cdn.example/video.mp4",
            "http://downloads.example/audio.mp3"
        ).forEach { assertTrue("Expected direct HTTP(S) target: $it", isAllowedDownloadTarget(it)) }
    }
}
