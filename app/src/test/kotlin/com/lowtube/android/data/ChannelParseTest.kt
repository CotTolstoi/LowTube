package com.lowtube.android.data

import com.lowtube.android.model.ChannelTabEndpoint
import com.lowtube.android.model.ChannelTabKind
import com.lowtube.android.model.canonicalChannelBaseUrl
import com.lowtube.android.model.channelTabUrl
import com.lowtube.android.model.parseChannelTabFromUrl
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelParseTest {
    private val parser = InnerTubeSearchRepository(context = null)

    @Test
    fun parsesAllSixTabsAndHome() {
        val json = """
            {
              "header": {
                "c4TabbedHeaderRenderer": {
                  "channelId": "UC1234567890123456789012",
                  "title": "Test Channel",
                  "subscriberCountText": {"simpleText": "250K subscribers"}
                }
              },
              "contents": {
                "twoColumnBrowseResultsRenderer": {
                  "tabs": [
                    {
                      "tabRenderer": {
                        "title": "Home",
                        "selected": true,
                        "endpoint": {"browseEndpoint": {"browseId": "UC1234567890123456789012", "canonicalBaseUrl": "/@test/featured"}},
                        "content": {
                          "sectionListRenderer": {
                            "contents": [
                              {
                                "itemSectionRenderer": {
                                  "contents": [
                                    {
                                      "shelfRenderer": {
                                        "title": {"simpleText": "Popular uploads"},
                                        "endpoint": {"browseEndpoint": {"canonicalBaseUrl": "/@test/videos"}},
                                        "content": {
                                          "horizontalListRenderer": {
                                            "items": [
                                              {"gridVideoRenderer": {"videoId": "vidHome0001", "title": {"simpleText": "Home Video"}}}
                                            ]
                                          }
                                        }
                                      }
                                    },
                                    {
                                      "reelShelfRenderer": {
                                        "title": {"simpleText": "Shorts"},
                                        "items": [
                                          {"shortsLockupViewModel": {"onTap": {"innertubeCommand": {"reelWatchEndpoint": {"videoId": "shtHome0001"}}}, "overlayMetadata": {"primaryText": {"content": "Home Short"}}}}
                                        ]
                                      }
                                    }
                                  ]
                                }
                              }
                            ]
                          }
                        }
                      }
                    },
                    {"tabRenderer": {"title": "Videos", "endpoint": {"browseEndpoint": {"browseId": "UC1234567890123456789012", "params": "pVid", "canonicalBaseUrl": "/@test/videos"}}}},
                    {"tabRenderer": {"title": "Shorts", "endpoint": {"browseEndpoint": {"browseId": "UC1234567890123456789012", "params": "pSht", "canonicalBaseUrl": "/@test/shorts"}}}},
                    {"tabRenderer": {"title": "Live", "endpoint": {"browseEndpoint": {"browseId": "UC1234567890123456789012", "params": "pLiv", "canonicalBaseUrl": "/@test/streams"}}}},
                    {"tabRenderer": {"title": "Playlists", "endpoint": {"browseEndpoint": {"browseId": "UC1234567890123456789012", "params": "pPls", "canonicalBaseUrl": "/@test/playlists"}}}},
                    {"expandableTabRenderer": {"title": "About", "endpoint": {"browseEndpoint": {"browseId": "UC1234567890123456789012", "params": "pAbt", "canonicalBaseUrl": "/@test/about"}}}}
                  ]
                }
              }
            }
        """.trimIndent()

        val page = parser.parseChannelBrowsePage(JSONObject(json), ChannelTabKind.HOME)
        assertEquals(ChannelTabKind.HOME, page.activeTab)
        assertEquals("Test Channel", page.header?.title)
        assertEquals(6, page.tabs.size)
        assertEquals(ChannelTabKind.entries, page.tabs.map { it.kind })
        assertEquals("pVid", page.tabs.first { it.kind == ChannelTabKind.VIDEOS }.params)
        assertEquals(2, page.homeSections.size)
        assertEquals(ChannelTabKind.VIDEOS, page.homeSections[0].targetTab)
        assertEquals(ChannelTabKind.SHORTS, page.homeSections[1].targetTab)
        assertEquals(listOf("vidHome0001", "shtHome0001"), page.items.map { it.id })
    }

    @Test
    fun parsesLegacyAboutFull() {
        val longBio = "Legacy bio start " + "X".repeat(750)
        val json = """
            {
              "contents": {
                "twoColumnBrowseResultsRenderer": {
                  "tabs": [
                    {
                      "tabRenderer": {
                        "title": "About",
                        "selected": true,
                        "endpoint": {"browseEndpoint": {"canonicalBaseUrl": "/@legacy/about"}},
                        "content": {
                          "sectionListRenderer": {
                            "contents": [
                              {
                                "itemSectionRenderer": {
                                  "contents": [
                                    {
                                      "channelAboutFullMetadataRenderer": {
                                        "description": {"simpleText": "$longBio"},
                                        "subscriberCountText": {"simpleText": "1.2M subscribers"},
                                        "videoCountText": {"simpleText": "300 videos"},
                                        "viewCountText": {"simpleText": "50,000,000 views"},
                                        "joinedDateText": {"runs": [{"text": "Joined "}, {"text": "May 1, 2018"}]},
                                        "country": {"simpleText": "Ukraine"},
                                        "canonicalChannelUrl": "https://www.youtube.com/channel/UC1234567890123456789012",
                                        "primaryLinks": [
                                          {"title": {"simpleText": "Site"}, "navigationEndpoint": {"urlEndpoint": {"url": "https://www.youtube.com/redirect?q=https%3A%2F%2Flowtube.example%2Fdocs"}}},
                                          {"title": {"simpleText": "Bad"}, "navigationEndpoint": {"urlEndpoint": {"url": "javascript:alert(1)"}}}
                                        ]
                                      }
                                    }
                                  ]
                                }
                              }
                            ]
                          }
                        }
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val page = parser.parseChannelBrowsePage(JSONObject(json), ChannelTabKind.ABOUT)
        val about = page.about
        assertNotNull(about)
        assertTrue(about!!.description.length > 700)
        assertEquals(longBio, about.description)
        assertEquals("1.2M subscribers", about.subscriberCountText)
        assertEquals("300 videos", about.videoCountText)
        assertEquals("50,000,000 views", about.viewCountText)
        assertEquals("Joined May 1, 2018", about.joinedDateText)
        assertEquals("Ukraine", about.country)
        assertEquals(1, about.links.size)
        assertEquals("https://lowtube.example/docs", about.links.single().url)
    }

    @Test
    fun parsesModernAboutVm() {
        val longBio = "Modern bio start " + "Y".repeat(820)
        val json = """
            {
              "onResponseReceivedEndpoints": [
                {
                  "showEngagementPanelEndpoint": {
                    "engagementPanel": {
                      "engagementPanelSectionListRenderer": {
                        "content": {
                          "sectionListRenderer": {
                            "contents": [
                              {
                                "itemSectionRenderer": {
                                  "contents": [
                                    {
                                      "aboutChannelRenderer": {
                                        "metadata": {
                                          "aboutChannelViewModel": {
                                            "description": "$longBio",
                                            "subscriberCountText": "900K subscribers",
                                            "videoCountText": "140 videos",
                                            "viewCountText": "12M views",
                                            "joinedDateText": "Joined Oct 12, 2020",
                                            "country": "Poland",
                                            "displayCanonicalChannelUrl": "https://www.youtube.com/@modern",
                                            "links": [
                                              {
                                                "channelExternalLinkViewModel": {
                                                  "title": {"content": "GitHub"},
                                                  "link": {
                                                    "content": "github.com/example",
                                                    "commandRuns": [
                                                      {"onTap": {"innertubeCommand": {"urlEndpoint": {"url": "/redirect?event=channel_description&q=https%3A%2F%2Fgithub.com%2Fexample"}}}}
                                                    ]
                                                  }
                                                }
                                              }
                                            ]
                                          }
                                        }
                                      }
                                    }
                                  ]
                                }
                              }
                            ]
                          }
                        }
                      }
                    }
                  }
                }
              ]
            }
        """.trimIndent()

        val page = parser.parseChannelBrowsePage(JSONObject(json), ChannelTabKind.ABOUT)
        val about = page.about
        assertNotNull(about)
        assertTrue(about!!.description.length > 800)
        assertEquals(longBio, about.description)
        assertEquals("Poland", about.country)
        assertEquals("https://www.youtube.com/@modern", about.canonicalChannelUrl)
        assertEquals("https://github.com/example", about.links.single().url)
    }

    @Test
    fun mergesHeaderAndCanonical() {
        val json = """
            {
              "header": {
                "pageHeaderRenderer": {
                  "content": {
                    "pageHeaderViewModel": {
                      "title": {"dynamicTextViewModel": {"text": {"content": "Merged Title"}}}
                    }
                  }
                }
              },
              "metadata": {
                "channelMetadataRenderer": {
                  "externalId": "UC1234567890123456789012",
                  "title": "Fallback Title",
                  "channelUrl": "https://www.youtube.com/channel/UC1234567890123456789012",
                  "description": "Short metadata description"
                }
              },
              "contents": {"twoColumnBrowseResultsRenderer": {"tabs": []}}
            }
        """.trimIndent()

        val page = parser.parseChannelBrowsePage(JSONObject(json), ChannelTabKind.VIDEOS)
        assertEquals("UC1234567890123456789012", page.channelId)
        assertEquals("Merged Title", page.header?.title)
        assertEquals("Short metadata description", page.header?.description)
        assertEquals("https://www.youtube.com/@handle", canonicalChannelBaseUrl("https://m.youtube.com/@handle/shorts"))
        assertNull(canonicalChannelBaseUrl("https://evil.example.com/@handle"))
        assertNull(canonicalChannelBaseUrl("https://user:pass@www.youtube.com/@handle"))
        assertEquals(ChannelTabKind.SHORTS, parseChannelTabFromUrl("https://www.youtube.com/@handle/shorts"))
        assertEquals(ChannelTabKind.ABOUT, parseChannelTabFromUrl("https://www.youtube.com/@handle/about"))
        assertEquals("https://www.youtube.com/@handle/streams", channelTabUrl("https://www.youtube.com/@handle", ChannelTabKind.LIVE))
    }

    @Test
    fun validatesChannelUrlPaths() {
        assertFalse(parser.isChannelUrl("https://www.youtube.com/channel/"))
        assertFalse(parser.isChannelUrl("https://www.youtube.com/c/"))
        assertFalse(parser.isChannelUrl("https://www.youtube.com/user/"))
        assertFalse(parser.isChannelUrl("https://www.youtube.com/@"))
        assertTrue(parser.isChannelUrl("https://www.youtube.com/channel/UC1234567890123456789012"))
        assertTrue(parser.isChannelUrl("https://www.youtube.com/@demo"))
    }

    @Test
    fun resolvesTabByUrlWhenEmpty() {
        val videosNoParams = ChannelTabEndpoint(
            kind = ChannelTabKind.VIDEOS,
            browseId = "UC1234567890123456789012",
            params = "",
            url = "https://www.youtube.com/@demo/videos",
        )
        assertTrue(parser.shouldResolveChannelTabByUrl(ChannelTabKind.VIDEOS, videosNoParams))
        assertEquals(
            "https://www.youtube.com/@demo/videos",
            parser.resolveChannelTabTargetUrl("https://www.youtube.com/@demo", ChannelTabKind.VIDEOS, videosNoParams),
        )

        val homeNoParams = ChannelTabEndpoint(
            kind = ChannelTabKind.HOME,
            browseId = "UC1234567890123456789012",
            params = "",
            url = "https://www.youtube.com/@demo/featured",
        )
        assertFalse(parser.shouldResolveChannelTabByUrl(ChannelTabKind.HOME, homeNoParams))

        val videosWithParams = videosNoParams.copy(params = "pVid")
        assertFalse(parser.shouldResolveChannelTabByUrl(ChannelTabKind.VIDEOS, videosWithParams))
    }
}
