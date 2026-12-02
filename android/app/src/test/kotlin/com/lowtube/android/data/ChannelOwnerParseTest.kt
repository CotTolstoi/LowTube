package com.lowtube.android.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class ChannelOwnerParseTest {
    private val parser = InnerTubeSearchRepository(context = null)

    @Test
    fun parsesVideoOwnerRendererFromWatchNext() {
        val json = """
            {
              "contents": {
                "twoColumnWatchNextResults": {
                  "results": {
                    "results": {
                      "contents": [
                        {
                          "videoSecondaryInfoRenderer": {
                            "owner": {
                              "videoOwnerRenderer": {
                                "thumbnail": {
                                  "thumbnails": [
                                    {"url": "https://yt3.ggpht.com/ytc/owner-avatar=s88-c-k-c0x00ffffff-no-rj", "width": 88, "height": 88}
                                  ]
                                },
                                "title": {
                                  "runs": [
                                    {
                                      "text": "Owner Channel",
                                      "navigationEndpoint": {
                                        "browseEndpoint": {"browseId": "UC1234567890123456789012"}
                                      }
                                    }
                                  ]
                                },
                                "subscriberCountText": {"simpleText": "1.5M subscribers"},
                                "navigationEndpoint": {
                                  "browseEndpoint": {"browseId": "UC1234567890123456789012"}
                                }
                              }
                            }
                          }
                        }
                      ]
                    }
                  },
                  "secondaryResults": {
                    "secondaryResults": {
                      "results": [
                        {
                          "compactVideoRenderer": {
                            "videoId": "relVid00001",
                            "title": {"simpleText": "Related Video"}
                          }
                        }
                      ]
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val page = parser.parseSearchPage(JSONObject(json), includeSecondaryContents = true)
        val header = page.channelHeader
        assertNotNull(header)
        assertEquals("UC1234567890123456789012", header!!.channelId)
        assertEquals("Owner Channel", header.title)
        assertEquals("https://yt3.ggpht.com/ytc/owner-avatar=s88-c-k-c0x00ffffff-no-rj", header.avatarUrl)
        assertEquals("1.5M subscribers", header.subscriberCountText)
        assertEquals(listOf("relVid00001"), page.items.map { it.id })
    }

    @Test
    fun parsesProtocolRelativeAvatarAndHandleFallbackChannelId() {
        val json = """
            {
              "contents": {
                "twoColumnWatchNextResults": {
                  "results": {
                    "results": {
                      "contents": [
                        {
                          "videoSecondaryInfoRenderer": {
                            "owner": {
                              "videoOwnerRenderer": {
                                "thumbnail": {
                                  "thumbnails": [
                                    {"url": "//yt3.ggpht.com/proto-rel=s88", "width": 88, "height": 88}
                                  ]
                                },
                                "title": {
                                  "runs": [
                                    {
                                      "text": "Handle Channel",
                                      "navigationEndpoint": {
                                        "browseEndpoint": {"browseId": "UC1234567890123456789012"}
                                      }
                                    }
                                  ]
                                },
                                "navigationEndpoint": {
                                  "browseEndpoint": {"browseId": "@SomeHandle"}
                                }
                              }
                            }
                          }
                        }
                      ]
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val page = parser.parseSearchPage(JSONObject(json), includeSecondaryContents = false)
        val header = page.channelHeader
        assertNotNull(header)
        assertEquals("UC1234567890123456789012", header!!.channelId)
        assertEquals("https://yt3.ggpht.com/proto-rel=s88", header.avatarUrl)
    }
}
