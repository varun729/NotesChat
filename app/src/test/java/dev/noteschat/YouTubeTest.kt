package dev.noteschat

import dev.noteschat.data.YouTube
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class YouTubeTest {
    private fun problem(code: Int, body: String): String =
        try { YouTube { _, _ -> code to body }.playlists("made-up-token"); "" } catch (e: YouTube.Problem) { e.message!! }

    @Test fun `playlists are read, and nothing is written`() {
        val urls = mutableListOf<String>()
        val body = """{"pageInfo":{"totalResults":73},"items":[{"id":"PL1","snippet":{"title":"Drive"},"contentDetails":{"itemCount":12},"status":{"privacyStatus":"private"}},{"id":"PL2","snippet":{"title":"Old"}}]}"""
        val (lists, all) = YouTube { url, _ -> urls += url; 200 to body }.playlists("made-up-token")
        assertEquals(listOf(YouTube.Playlist("PL1", "Drive", 12, "private"), YouTube.Playlist("PL2", "Old", 0, "")), lists)
        assertEquals(73, all)
        assertTrue(urls.single().startsWith("https://www.googleapis.com/youtube/v3/playlists?") && "made-up-token" !in urls.single())
        assertEquals(0, YouTube { _, _ -> 200 to "{}" }.playlists("t").second)
    }

    @Test fun `problems are explained without the token`() {
        fun error(reason: String) = """{"error":{"code":403,"message":"for made-up-token","errors":[{"reason":"$reason"}]}}"""
        assertTrue("not switched on" in problem(403, error("accessNotConfigured")))
        assertTrue("daily limit" in problem(403, error("quotaExceeded")))
        assertTrue("no YouTube channel" in problem(401, error("youtubeSignupRequired")))
        assertTrue("expired" in problem(401, error("authError")))
        assertEquals("YouTube refused this (code 500, backendError).", problem(500, error("backendError")))
        assertTrue("does not understand" in problem(502, "<html>"))
        for (p in listOf(problem(403, error("x")), problem(502, "made-up-token"))) assertFalse("made-up-token" in p)
    }
}
