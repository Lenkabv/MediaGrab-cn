package media.grab.os.extractor

import media.grab.os.data.cookies.CookieStore
import media.grab.os.data.model.DownloadFormat
import media.grab.os.data.model.MediaType
import media.grab.os.data.model.Platform
import media.grab.os.data.preferences.AppLanguage
import media.grab.os.extractor.extractors.InstagramExtractor
import media.grab.os.i18n.AppStrings
import media.grab.os.i18n.localizedLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InstagramExtractorTest {

    @Test
    fun `extractShortcode and shortcodeToMediaId handle user reel URL`() {
        val url = "https://www.instagram.com/reel/DerntCsxiG1/?lqvp=MTNqMzU2bzFhNHFxbA=="
        assertEquals(Platform.INSTAGRAM, Platform.fromUrl(url))
        val sc = InstagramExtractor.extractShortcode(url)
        assertEquals("DerntCsxiG1", sc)
        assertEquals("4011474512192610741", InstagramExtractor.shortcodeToMediaId(sc!!))
    }

    @Test
    fun `isRulingGated detects restricted content ruling`() {
        val restricted = """
            {"title":"This content isn't available to everyone","gating_type_thrift":3,"status":"ok"}
        """.trimIndent()
        val open = """{"gating_type_thrift":null,"status":"ok"}"""
        assertTrue(InstagramExtractor.isRulingGated(restricted))
        assertFalse(InstagramExtractor.isRulingGated(open))
    }

    @Test
    fun `parseMediaInfoJson parses reel video and carousel items`() {
        val reelJson = """
            {
              "items": [
                {
                  "user": { "username": "creator" },
                  "caption": { "text": "Cool reel" },
                  "video_versions": [
                    { "width": 480, "height": 854, "url": "https://cdninstagram.com/low.mp4" },
                    { "width": 1080, "height": 1920, "url": "https://cdninstagram.com/hd.mp4" }
                  ],
                  "image_versions2": {
                    "candidates": [
                      { "width": 1080, "height": 1920, "url": "https://cdninstagram.com/thumb.jpg" }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()
        val reelRes = InstagramExtractor.parseMediaInfoJson(reelJson, "DerntCsxiG1")
        assertEquals(1, reelRes.size)
        assertEquals(MediaType.VIDEO, reelRes[0].mediaType)
        assertEquals("https://cdninstagram.com/hd.mp4", reelRes[0].downloadUrl)
        assertEquals("https://cdninstagram.com/thumb.jpg", reelRes[0].thumbnailUrl)
        assertEquals("@creator - Cool reel", reelRes[0].title)

        val carouselJson = """
            {
              "items": [
                {
                  "user": { "username": "gallery" },
                  "carousel_media": [
                    {
                      "image_versions2": {
                        "candidates": [
                          { "width": 1080, "height": 1080, "url": "https://cdninstagram.com/p1.jpg" }
                        ]
                      }
                    },
                    {
                      "video_versions": [
                        { "width": 720, "height": 1280, "url": "https://cdninstagram.com/p2.mp4" }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
        val carouselRes = InstagramExtractor.parseMediaInfoJson(carouselJson, "ABC")
        assertEquals(2, carouselRes.size)
        assertEquals(MediaType.IMAGE, carouselRes[0].mediaType)
        assertEquals(MediaType.VIDEO, carouselRes[1].mediaType)
    }

    @Test
    fun `parseGraphQlJson parses polaris and xdt_shortcode_media responses`() {
        val polarisJson = """
            {
              "data": {
                "xig_polaris_media": {
                  "if_not_gated_logged_out": {
                    "user": { "username": "pubuser" },
                    "caption": { "text": "Public clip" },
                    "video_versions": [
                      { "width": 1080, "height": 1920, "url": "https://cdninstagram.com/pub.mp4" }
                    ]
                  }
                }
              }
            }
        """.trimIndent()
        val res = InstagramExtractor.parseGraphQlJson(polarisJson, "Pub1")
        assertEquals(1, res.size)
        assertEquals(MediaType.VIDEO, res[0].mediaType)
        assertEquals("https://cdninstagram.com/pub.mp4", res[0].downloadUrl)
    }

    @Test
    fun `CookieStore parses WebView cookie header and formats Netscape file`() {
        val raw = "csrftoken=abc123; sessionid=999%3Axyz; ds_user_id=42"
        val map = CookieStore.parseCookieHeader(raw)
        assertEquals("abc123", map["csrftoken"])
        assertEquals("999%3Axyz", map["sessionid"])
        val netscape = CookieStore.toNetscapeCookieFile(map)
        assertTrue(netscape.startsWith("# Netscape HTTP Cookie File"))
        assertTrue(netscape.contains(".instagram.com\tTRUE\t/\tTRUE\t"))
        assertTrue(netscape.contains("\tsessionid\t999%3Axyz"))
    }

    @Test
    fun `CookieStore parses flexible cookie formats including Netscape HttpOnly and raw sessionid`() {
        val netscapeTxt = """
            # Netscape HTTP Cookie File
            .example.com	TRUE	/	TRUE	1893456000	other	ignore
            #HttpOnly_.instagram.com	TRUE	/	TRUE	1893456000	sessionid	12345%3Aabc
            .instagram.com	TRUE	/	TRUE	1893456000	csrftoken	tok999
        """.trimIndent()
        val parsedNetscape = CookieStore.parseFlexibleCookieInput(netscapeTxt)
        assertEquals("12345%3Aabc", parsedNetscape["sessionid"])
        assertEquals("tok999", parsedNetscape["csrftoken"])
        assertFalse(parsedNetscape.containsKey("other"))

        val headerInput = "Cookie: csrftoken=c1; sessionid=s1; ds_user_id=u1"
        val parsedHeader = CookieStore.parseFlexibleCookieInput(headerInput)
        assertEquals("s1", parsedHeader["sessionid"])
        assertEquals("c1", parsedHeader["csrftoken"])

        val bareToken = CookieStore.parseFlexibleCookieInput("987654321%3Atoken%3A28")
        assertEquals("987654321%3Atoken%3A28", bareToken["sessionid"])

        assertTrue(CookieStore.parseFlexibleCookieInput("   ").isEmpty())
    }

    @Test
    fun `AppStrings supports ZH and EN localization`() {
        val zh = AppStrings.forLanguage(AppLanguage.ZH)
        val en = AppStrings.forLanguage(AppLanguage.EN)
        assertNotEquals(zh.tabHome, en.tabHome)
        assertNotEquals(DownloadFormat.GIF.localizedLabel(zh), DownloadFormat.GIF.localizedLabel(en))
    }
}
