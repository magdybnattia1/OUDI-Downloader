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
