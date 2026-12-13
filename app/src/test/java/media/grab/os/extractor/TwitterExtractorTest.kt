package media.grab.os.extractor

import media.grab.os.data.model.MediaType
import media.grab.os.data.model.Platform
import media.grab.os.download.FileSaver
import media.grab.os.download.GifConverter
import media.grab.os.extractor.extractors.TwitterExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class TwitterExtractorTest {

    @Test
    fun `platform detection matches all X and Twitter hosts`() {
        val urls = listOf(
            "https://x.com/user/status/1234567890",
            "https://mobile.x.com/user/status/1234567890",
            "https://twitter.com/user/status/1234567890",
            "https://fxtwitter.com/user/status/1234567890",
            "https://vxtwitter.com/user/status/1234567890",
            "https://fixupx.com/user/status/1234567890",
            "https://t.co/abc123",
            "https://video.twimg.com/tweet_video/AbCdEf.mp4",
            "https://pbs.twimg.com/media/AbCdEf.jpg"
        )
        urls.forEach { url ->
            assertEquals("Expected TWITTER for $url", Platform.TWITTER, Platform.fromUrl(url))
        }
    }

    @Test
    fun `extractTweetId and isTwitterGifUrl handle standard and CDN URLs`() {
        assertEquals(
            "1890123456789012345",
            TwitterExtractor.extractTweetId("https://x.com/example/status/1890123456789012345?s=20")
        )
        assertEquals(
            "42",
            TwitterExtractor.extractTweetId("https://twitter.com/i/web/statuses/42")
        )
        assertNull(TwitterExtractor.extractTweetId("https://x.com/explore"))

        assertTrue(TwitterExtractor.isTwitterGifUrl("https://video.twimg.com/tweet_video/GAbC123.mp4"))
        assertFalse(TwitterExtractor.isTwitterGifUrl("https://video.twimg.com/ext_tw_video/123/pu/vid/720x720/a.mp4"))
        assertTrue(TwitterExtractor.syndicationToken("1890123456789012345").isNotBlank())
        assertNotEquals("0", TwitterExtractor.syndicationToken("1890123456789012345"))
    }

    @Test
    fun `parseFxTwitter detects GIF, video, photo, and quoted GIF`() {
        val gifJson = """
            {
              "code": 200,
              "tweet": {
                "text": "Funny cat reaction https://t.co/xyz",
                "author": { "screen_name": "catlover" },
                "media": {
                  "videos": [
                    {
                      "type": "gif",
                      "url": "https://video.twimg.com/tweet_video/CatGif01.mp4",
                      "thumbnail_url": "https://pbs.twimg.com/tweet_video_thumb/CatGif01.jpg"
                    }
                  ]
                }
              }
            }
        """.trimIndent()
        val gifRes = TwitterExtractor.parseFxTwitter(gifJson, "1001")
        assertEquals(1, gifRes.size)
        assertEquals(MediaType.GIF, gifRes[0].mediaType)
        assertTrue(gifRes[0].isAnimatedGif)
        assertEquals("https://video.twimg.com/tweet_video/CatGif01.mp4", gifRes[0].downloadUrl)
        assertEquals("@catlover - Funny cat reaction", gifRes[0].title)

        val videoAndPhotoJson = """
            {
              "code": 200,
              "tweet": {
                "text": "Clip and pic",
                "author": { "screen_name": "poster" },
                "media": {
                  "all": [
                    {
                      "type": "video",
                      "url": "https://video.twimg.com/ext_tw_video/99/pu/vid/a.mp4",
                      "thumbnail_url": "https://pbs.twimg.com/ext_tw_video_thumb/99/pu/img/a.jpg"
                    },
                    {
                      "type": "photo",
                      "url": "https://pbs.twimg.com/media/Photo01.png?format=png"
                    }
                  ]
                }
              }
            }
        """.trimIndent()
        val mixedRes = TwitterExtractor.parseFxTwitter(videoAndPhotoJson, "1002")
        assertEquals(2, mixedRes.size)
        assertEquals(MediaType.VIDEO, mixedRes[0].mediaType)
        assertFalse(mixedRes[0].isAnimatedGif)
        assertEquals(MediaType.IMAGE, mixedRes[1].mediaType)
        assertEquals("png", mixedRes[1].suggestedExtension)

        val quoteGifJson = """
            {
              "code": 200,
              "tweet": {
                "text": "Mood",
                "author": { "screen_name": "quoter" },
                "quote": {
                  "media": {
                    "videos": [
                      {
                        "type": "video",
                        "url": "https://video.twimg.com/tweet_video/QuotedGif.mp4"
                      }
                    ]
                  }
                }
              }
            }
        """.trimIndent()
        val quoteRes = TwitterExtractor.parseFxTwitter(quoteGifJson, "1003")
        assertEquals(1, quoteRes.size)
        assertEquals(MediaType.GIF, quoteRes[0].mediaType)
        assertTrue(quoteRes[0].isAnimatedGif)
    }

    @Test
    fun `parseVxTwitter handles explicit gif type, tweet_video URL, and image`() {
        val json = """
            {
              "user_screen_name": "vxuser",
              "text": "Testing vx",
              "media_extended": [
                {
                  "type": "gif",
                  "url": "https://video.twimg.com/tweet_video/One.mp4",
                  "thumbnail_url": "https://pbs.twimg.com/tweet_video_thumb/One.jpg"
                },
                {
                  "type": "video",
                  "url": "https://video.twimg.com/tweet_video/Two.mp4"
                },
                {
                  "type": "image",
                  "url": "https://pbs.twimg.com/media/Three.jpg"
                }
              ]
            }
        """.trimIndent()
        val res = TwitterExtractor.parseVxTwitter(json, "2001")
        assertEquals(3, res.size)
        assertEquals(MediaType.GIF, res[0].mediaType)
        assertTrue(res[0].isAnimatedGif)
        assertEquals(MediaType.GIF, res[1].mediaType)
        assertTrue(res[1].isAnimatedGif)
        assertEquals(MediaType.IMAGE, res[2].mediaType)
    }

    @Test
    fun `parseSyndication selects animated_gif, highest bitrate mp4, and photo`() {
        val json = """
            {
              "text": "Syndication test",
              "user": { "screen_name": "synd" },
              "mediaDetails": [
                {
                  "type": "animated_gif",
                  "media_url_https": "https://pbs.twimg.com/tweet_video_thumb/S1.jpg",
                  "video_info": {
                    "variants": [
                      { "bitrate": 0, "content_type": "video/mp4", "url": "https://video.twimg.com/tweet_video/S1.mp4" }
                    ]
                  }
                },
                {
                  "type": "video",
                  "media_url_https": "https://pbs.twimg.com/ext_tw_video_thumb/S2.jpg",
                  "video_info": {
                    "variants": [
                      { "content_type": "application/x-mpegURL", "url": "https://video.twimg.com/pl.m3u8" },
                      { "bitrate": 632000, "content_type": "video/mp4", "url": "https://video.twimg.com/low.mp4" },
                      { "bitrate": 2176000, "content_type": "video/mp4", "url": "https://video.twimg.com/high.mp4" }
                    ]
                  }
                },
                {
                  "type": "photo",
                  "media_url_https": "https://pbs.twimg.com/media/S3.jpg"
                }
              ]
            }
        """.trimIndent()
        val res = TwitterExtractor.parseSyndication(json, "3001")
        assertEquals(3, res.size)
        assertEquals(MediaType.GIF, res[0].mediaType)
        assertTrue(res[0].isAnimatedGif)
        assertEquals("https://video.twimg.com/tweet_video/S1.mp4", res[0].downloadUrl)

        assertEquals(MediaType.VIDEO, res[1].mediaType)
        assertFalse(res[1].isAnimatedGif)
        assertEquals("https://video.twimg.com/high.mp4", res[1].downloadUrl)

        assertEquals(MediaType.IMAGE, res[2].mediaType)
        assertEquals("https://pbs.twimg.com/media/S3.jpg?name=orig", res[2].downloadUrl)
    }

    @Test
    fun `FileSaver mime and filename sanitization preserve gif extension`() {
        assertEquals("image/gif", FileSaver.mimeFor(MediaType.GIF, "gif"))
        assertEquals("@user - v1.2.gif", FileSaver.buildSafeFileName("@user - v1.2", "gif"))
        assertEquals("already.gif", FileSaver.buildSafeFileName("already.gif", "gif"))

        val longTitle = "a".repeat(250)
        val safe = FileSaver.buildSafeFileName(longTitle, "gif")
        assertTrue(safe.endsWith(".gif"))
        assertTrue(safe.length <= 180)
    }

    @Test
    fun `GifConverter isRealGif validates GIF89a, GIF87a, and rejects MP4`() {
        val dir = Files.createTempDirectory("gif_test_").toFile()
        try {
            val gif89 = File(dir, "a.gif").apply { writeBytes("GIF89a\u0001\u0000".toByteArray(Charsets.US_ASCII)) }
            val gif87 = File(dir, "b.gif").apply { writeBytes("GIF87a\u0001\u0000".toByteArray(Charsets.US_ASCII)) }
            val mp4 = File(dir, "c.mp4").apply { writeBytes(byteArrayOf(0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70)) }

            assertTrue(GifConverter.isRealGif(gif89))
            assertTrue(GifConverter.isRealGif(gif87))
            assertFalse(GifConverter.isRealGif(mp4))
            assertFalse(GifConverter.isRealGif(File(dir, "missing.gif")))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `upgradeTwitterImageUrl requests original quality and parseFxTwitter picks highest variant`() {
        assertEquals(
            "https://pbs.twimg.com/media/Abc123?format=jpg&name=orig",
            TwitterExtractor.upgradeTwitterImageUrl("https://pbs.twimg.com/media/Abc123?format=jpg&name=small")
        )
        assertEquals(
            "https://pbs.twimg.com/media/Abc123.jpg?name=orig",
            TwitterExtractor.upgradeTwitterImageUrl("https://pbs.twimg.com/media/Abc123.jpg")
        )

        val multiJson = """
            {
              "code": 200,
              "tweet": {
                "text": "Batch test",
                "author": { "screen_name": "batcher" },
                "media": {
                  "all": [
                    {
                      "type": "gif",
                      "url": "https://video.twimg.com/tweet_video/G1.mp4",
                      "variants": [
                        { "bitrate": 1000, "content_type": "video/mp4", "url": "https://video.twimg.com/tweet_video/G1_low.mp4" },
                        { "bitrate": 5000, "content_type": "video/mp4", "url": "https://video.twimg.com/tweet_video/G1_high.mp4" }
                      ]
                    },
                    {
                      "type": "photo",
                      "url": "https://pbs.twimg.com/media/P1?format=jpg&name=medium"
                    }
                  ]
                }
              }
            }
        """.trimIndent()
        val list = TwitterExtractor.parseFxTwitter(multiJson, "999")
        assertEquals(2, list.size)
        assertEquals(MediaType.GIF, list[0].mediaType)
        assertEquals("https://video.twimg.com/tweet_video/G1_high.mp4", list[0].downloadUrl)
        assertEquals(MediaType.IMAGE, list[1].mediaType)
        assertEquals("https://pbs.twimg.com/media/P1?format=jpg&name=orig", list[1].downloadUrl)
    }
}
