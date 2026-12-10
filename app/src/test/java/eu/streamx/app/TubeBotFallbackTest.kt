package eu.streamx.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TubeBotFallbackTest {
    @Test
    fun detectsLoginRequiredNotABotOnPlayerEndpoint() {
        val url = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
        val body = """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm that you're not a bot"}}"""
        assertTrue(isYoutubeBotBlock(url, 200, body))
    }

    @Test
    fun ignoresNormalPlayerResponseAndAgeRestriction() {
        val url = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
        assertFalse(isYoutubeBotBlock(url, 200, """{"playabilityStatus":{"status":"OK"}}"""))
        assertFalse(isYoutubeBotBlock(url, 200, """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"This video may be inappropriate for some users."}}"""))
        assertFalse(isYoutubeBotBlock("https://www.youtube.com/youtubei/v1/search", 200, """{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm that you're not a bot"}"""))
        assertFalse(isYoutubeBotBlock(url, 403, """{"status":"LOGIN_REQUIRED","reason":"not a bot"}"""))
    }

    @Test
    fun rateLimitFlagTracksCooldownAndClears() {
        Tube.clearRateLimit()
        assertFalse(Tube.isRateLimited())
        Tube.markRateLimited(60_000L)
        assertTrue(Tube.isRateLimited())
        Tube.clearRateLimit()
        assertFalse(Tube.isRateLimited())
    }
}
