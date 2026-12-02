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
            "https://www.youtube-nocookie.com/embed/abc",
            "https://googlevideo.com/videoplayback",
            "https://rr1---sn-example.googlevideo.com/videoplayback"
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
    fun rejectsYouTubePagesAndMediaCdnAsDownloadTargets() {
        listOf(
            "https://youtube.com/watch?v=abc",
            "https://www.youtube.com/shorts/abc",
            "https://youtu.be/abc",
            "https://youtube-nocookie.com/embed/abc",
            "https://googlevideo.com/videoplayback",
            "https://rr1---sn-example.googlevideo.com/videoplayback"
        ).forEach {
            assertTrue("Expected YouTube URL: $it", isYouTubeUrl(it))
            assertFalse("YouTube URL must not be a download target: $it", isAllowedDownloadTarget(it))
            assertFalse("YouTube URL must not be a redirect target: $it", isAllowedRedirectTarget(it))
        }
    }

    @Test
    fun acceptsOnlyOrdinaryDirectHttpTargetsAndSecureRedirects() {
        listOf("https://cdn.example/video.mp4", "http://downloads.example/audio.mp3")
            .forEach { assertTrue("Expected direct HTTP(S) target: $it", isAllowedDownloadTarget(it)) }
        assertTrue(isAllowedRedirectTarget("https://cdn.example/video.mp4"))
        assertFalse(isAllowedRedirectTarget("http://cdn.example/video.mp4"))
        assertFalse(isAllowedRedirectTarget("https://youtube.com/watch?v=abc"))
    }

    @Test
    fun rejectsNonHttpTargetsEvenWhenReturnedByAnApi() {
        listOf("ftp://cdn.example/video.mp4", "file:///sdcard/video.mp4", "javascript:alert(1)", "not a URL")
            .forEach { assertFalse("Must not be a download target: $it", isAllowedDownloadTarget(it)) }
    }
}
