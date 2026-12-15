package com.shiro.reband

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class WebTileEngineTest {

    @Test
    fun parsesRss2FeedStripsHtmlAndCapsAtEightPages() {
        val items = (1..10).joinToString("\n") { i ->
            """
            <item>
              <title>Post #$i</title>
              <description><![CDATA[<p>Hello &amp; <b>world $i</b></p>]]></description>
              <pubDate>Tue, 01 Dec 2026 10:0$i:00 GMT</pubDate>
            </item>
            """.trimIndent()
        }
        val rss = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0">
              <channel>
                <title>JohanPersson.nu</title>
                $items
              </channel>
            </rss>
        """.trimIndent()

        val inspected = WebTileEngine.inspectBody(rss, WebTileResourceStyle.FEED)
        assertEquals(WebTileContentFormat.XML, inspected.format)
        assertEquals(10, inspected.feedItemCount)
        assertTrue(inspected.tree.isNotEmpty())

        val manifest = WebTileManifest(
            name = "Blog",
            resources = listOf(
                WebTileResource(
                    url = "https://example.com/rss",
                    style = WebTileResourceStyle.FEED,
                    content = mapOf(
                        "channelTitle" to "/rss/channel/title",
                        "itemTitle" to "title",
                        "itemBody" to "description"
                    )
                )
            ),
            pages = listOf(
                WebTilePage(
                    layout = "MSBand_ScrollingText",
                    textBindings = listOf(
                        WebTileTextBinding(1, "{{channelTitle}}"),
                        WebTileTextBinding(2, "{{itemTitle}} - {{itemBody}}")
                    )
                )
            )
        )

        val tileId = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val rendered = WebTileEngine.renderManifest(
            manifest = manifest,
            fetchedBodies = listOf(rss),
            tileId = tileId,
            iconAliasToSlot = emptyMap(),
            previousFingerprints = emptyList(),
            baselineSeeded = true
        )

        assertEquals(8, rendered.pages.size)
        val first = rendered.pages.first()
        assertEquals(WebTileLayout.SCROLLING_TEXT, first.layout)
        assertEquals("JohanPersson.nu", first.previewTexts[1])
        assertEquals("Post #1 - Hello & world 1", first.previewTexts[2])
        assertTrue(first.elements.any { it is BandTileInstaller.PageElement.WrappedText && it.elementId == 2.toShort() })
    }

    @Test
    fun parsesNamespacedAtomFeedWithLinkHrefAttributes() {
        val atom = """
            <?xml version="1.0" encoding="utf-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <title>Atom Blog</title>
              <entry>
                <title>Band 2 Lives</title>
                <link href="https://example.com/band2" rel="alternate"/>
                <summary>Great &quot;news&quot; today.</summary>
              </entry>
            </feed>
        """.trimIndent()

        val manifest = WebTileManifest(
            name = "Atom",
            resources = listOf(
                WebTileResource(
                    url = "https://example.com/atom",
                    style = WebTileResourceStyle.FEED,
                    content = mapOf(
                        "feedTitle" to "/feed/title",
                        "title" to "title",
                        "href" to "link/@href",
                        "summary" to "summary"
                    )
                )
            ),
            pages = listOf(
                WebTilePage(
                    layout = "MSBand_NoScrollingText",
                    textBindings = listOf(
                        WebTileTextBinding(1, "{{feedTitle}}"),
                        WebTileTextBinding(2, "{{title}}"),
                        WebTileTextBinding(3, "{{summary}} ({{href}})")
                    )
                )
            )
        )

        val rendered = WebTileEngine.renderManifest(
            manifest = manifest,
            fetchedBodies = listOf(atom),
            tileId = UUID.randomUUID(),
            iconAliasToSlot = emptyMap(),
            previousFingerprints = emptyList(),
            baselineSeeded = true
        )

        assertEquals(1, rendered.pages.size)
        assertEquals("Atom Blog", rendered.pages[0].previewTexts[1])
        assertEquals("Band 2 Lives", rendered.pages[0].previewTexts[2])
        assertEquals("Great \"news\" today. (https://example.com/band2)", rendered.pages[0].previewTexts[3])
    }

    @Test
    fun blocksXmlXxeDoctypePayloads() {
        val xxe = """
            <?xml version="1.0"?>
            <!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
            <rss><channel><title>&xxe;</title></channel></rss>
        """.trimIndent()
        assertThrows(IllegalArgumentException::class.java) {
            WebTileEngine.inspectBody(xxe, WebTileResourceStyle.SIMPLE)
        }
    }

    @Test
    fun evaluatesJsonSingleAndArrayFeedsAndMergesMultiResourceVariables() {
        val body1 = """{"current":{"temp_f":74.5,"cond":"Sunny"}}"""
        val body2 = """{"items":[{"name":"BTC","price":98500},{"name":"ETH","price":3600}]}"""

        val manifest = WebTileManifest(
            name = "Dashboard",
            resources = listOf(
                WebTileResource(
                    url = "https://example.com/weather.json",
                    style = WebTileResourceStyle.SIMPLE,
                    content = mapOf("temp" to "$.current['temp_f']", "cond" to "$.current.cond")
                ),
                WebTileResource(
                    url = "https://example.com/prices.json",
                    style = WebTileResourceStyle.SIMPLE,
                    content = mapOf("coin" to "$.items[0].name", "price" to "$.items[0].price")
                )
            ),
            pages = listOf(
                WebTilePage(
                    layout = "MSBand_SingleMetric",
                    textBindings = listOf(WebTileTextBinding(1, "{{cond}}"), WebTileTextBinding(2, "{{temp}}F"))
                ),
                WebTilePage(
                    layout = "MSBand_NoScrollingText",
                    textBindings = listOf(WebTileTextBinding(1, "{{coin}}"), WebTileTextBinding(2, "${'$'}{{price}}"))
                )
            )
        )

        val rendered = WebTileEngine.renderManifest(
            manifest = manifest,
            fetchedBodies = listOf(body1, body2),
            tileId = UUID.randomUUID(),
            iconAliasToSlot = emptyMap(),
            previousFingerprints = emptyList(),
            baselineSeeded = true
        )

        assertEquals(2, rendered.pages.size)
        assertEquals("74.5F", rendered.pages[0].previewTexts[2])
        assertEquals("BTC", rendered.pages[1].previewTexts[1])
        assertEquals("$98500", rendered.pages[1].previewTexts[2])

        // JSON array feed
        val feedManifest = WebTileManifest(
            name = "Prices",
            resources = listOf(
                WebTileResource("https://example.com/prices.json", WebTileResourceStyle.FEED, mapOf("name" to "name", "price" to "price"))
            ),
            pages = listOf(
                WebTilePage("MSBand_SingleMetric", textBindings = listOf(WebTileTextBinding(1, "{{name}}"), WebTileTextBinding(2, "{{price}}")))
            )
        )
        val feedRendered = WebTileEngine.renderManifest(
            manifest = feedManifest,
            fetchedBodies = listOf(body2),
            tileId = UUID.randomUUID(),
            iconAliasToSlot = emptyMap(),
            previousFingerprints = emptyList(),
            baselineSeeded = true
        )
        assertEquals(2, feedRendered.pages.size)
        assertEquals("ETH", feedRendered.pages[1].previewTexts[1])
    }

    @Test
    fun evaluatesConditionsWithPrecedenceNumericAndStringOperators() {
        val vars = mapOf("temp" to "82", "status" to "Heavy Rain", "flag" to "ok")
        assertTrue(WebTileEngine.evaluateCondition("true", vars))
        assertFalse(WebTileEngine.evaluateCondition("false", vars))
        assertTrue(WebTileEngine.evaluateCondition("{{temp}} > 80 && {{status}} contains \"rain\"", vars))
        assertFalse(WebTileEngine.evaluateCondition("{{temp}} < 50 || {{status}} !contains \"rain\"", vars))
        assertTrue(WebTileEngine.evaluateCondition("({{temp}} <= 50 || {{flag}} == \"OK\") && !({{temp}} == 0)", vars))
        assertTrue(WebTileEngine.evaluateCondition("{{temp}} >= 82 && {{temp}} != 100", vars))
    }

    @Test
    fun autoPopulatesDividerOnSingleMetricWithSecondaryOnlyWhenBothNonEmpty() {
        val json = """{"h":"NYC","s":"Clear","m":"72"}"""
        val manifestWithSecondary = WebTileManifest(
            name = "Sec",
            resources = listOf(WebTileResource("https://e.com", WebTileResourceStyle.SIMPLE, mapOf("h" to "$.h", "s" to "$.s", "m" to "$.m"))),
            pages = listOf(
                WebTilePage(
                    layout = "MSBand_SingleMetricWithSecondary",
                    textBindings = listOf(WebTileTextBinding(11, "{{h}}"), WebTileTextBinding(12, "{{s}}"), WebTileTextBinding(22, "{{m}}")),
                    iconBindings = listOf(WebTileIconBinding(21, listOf(WebTileIconCondition("true", "sun"))))
                )
            )
        )
        val withSec = WebTileEngine.renderManifest(
            manifestWithSecondary, listOf(json), UUID.randomUUID(), mapOf("sun" to 2), emptyList(), true
        )
        assertEquals("|", withSec.pages.single().previewTexts[13])
        assertTrue(withSec.pages.single().elements.any { it is BandTileInstaller.PageElement.Icon && it.elementId == 21.toShort() && it.iconIndex == 2.toShort() })

        val withoutSec = WebTileEngine.renderManifest(
            manifestWithSecondary, listOf("""{"h":"NYC","s":"","m":"72"}"""), UUID.randomUUID(), mapOf("sun" to 2), emptyList(), true
        )
        assertFalse(withoutSec.pages.single().previewTexts.containsKey(13))
    }

    @Test
    fun seedsNotificationBaselineOnFirstSyncAndEvaluatesEvenWhenPageHashUnchanged() {
        val manifest = WebTileManifest(
            name = "Alerts",
            resources = listOf(
                WebTileResource("https://e.com", WebTileResourceStyle.SIMPLE, mapOf("shown" to "$.shown", "hidden" to "$.hidden"))
            ),
            pages = listOf(
                WebTilePage("MSBand_SingleMetric", textBindings = listOf(WebTileTextBinding(1, "Status"), WebTileTextBinding(2, "{{shown}}")))
            ),
            notifications = listOf(
                WebTileNotificationRule(condition = "{{hidden}} > 10", title = "Spike", body = "Hidden={{hidden}}")
            )
        )
        val tileId = UUID.randomUUID()

        // First sync: condition already true -> baseline seeded silently, 0 alerts fired
        val first = WebTileEngine.renderManifest(
            manifest, listOf("""{"shown":"OK","hidden":15}"""), tileId, emptyMap(), emptyList(), baselineSeeded = false
        )
        assertTrue(first.seededBaseline)
        assertTrue(first.newlyTriggeredNotifications.isEmpty())
        assertEquals(1, first.updatedFingerprints.size)

        // Second sync: page text ("OK") UNCHANGED, hidden changed to 20 -> fires alert once!
        val second = WebTileEngine.renderManifest(
            manifest, listOf("""{"shown":"OK","hidden":20}"""), tileId, emptyMap(), first.updatedFingerprints, baselineSeeded = true
        )
        assertEquals(first.contentHash, second.contentHash)
        assertEquals(1, second.newlyTriggeredNotifications.size)
        assertEquals("Hidden=20", second.newlyTriggeredNotifications.single().body)

        // Third sync: identical data -> deduplicated, 0 alerts fired
        val third = WebTileEngine.renderManifest(
            manifest, listOf("""{"shown":"OK","hidden":20}"""), tileId, emptyMap(), second.updatedFingerprints, baselineSeeded = true
        )
        assertTrue(third.newlyTriggeredNotifications.isEmpty())
    }

    @Test
    fun truncatesVeryLongTextAndWrappedTextBindingsSafely() {
        val huge = "A".repeat(40_000)
        val json = """{"title":"$huge","body":"$huge"}"""
        val manifest = WebTileManifest(
            name = "Huge",
            resources = listOf(
                WebTileResource("https://e.com", WebTileResourceStyle.SIMPLE, mapOf("t" to "$.title", "b" to "$.body"))
            ),
            pages = listOf(
                WebTilePage(
                    layout = "MSBand_ScrollingText",
                    textBindings = listOf(WebTileTextBinding(1, "{{t}}"), WebTileTextBinding(2, "{{b}}"))
                )
            )
        )
        val rendered = WebTileEngine.renderManifest(manifest, listOf(json), UUID.randomUUID(), emptyMap(), emptyList(), true)
        val page = rendered.pages.single()
        assertTrue(page.previewTexts[1]!!.length <= WebTileEngine.MAX_TEXT_ELEMENT_CHARS)
        assertTrue(page.previewTexts[2]!!.length <= WebTileEngine.MAX_WRAPPED_TEXT_ELEMENT_CHARS)
        assertEquals(0, page.templateIndex)
    }

    @Test
    fun allowsDoctypeMentionInsideRssCdataWhileBlockingPrologDoctype() {
        val techRss = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0"><channel><title>DevBlog</title>
              <item><title>HTML5 Tip</title><description><![CDATA[Start with <!DOCTYPE html> always]]></description></item>
            </channel></rss>
        """.trimIndent()
        val inspected = WebTileEngine.inspectBody(techRss, WebTileResourceStyle.FEED)
        assertEquals(1, inspected.feedItemCount)
    }

    @Test
    fun skipsBlankFetchedBodiesInMultiResourcePreviewWithoutCrashing() {
        val manifest = WebTileManifest(
            name = "TwoSrc",
            resources = listOf(
                WebTileResource("https://e.com/1.json", WebTileResourceStyle.SIMPLE, mapOf("a" to "$.a")),
                WebTileResource("https://e.com/2.json", WebTileResourceStyle.SIMPLE, mapOf("b" to "$.b"))
            ),
            pages = listOf(
                WebTilePage("MSBand_SingleMetric", textBindings = listOf(WebTileTextBinding(1, "A"), WebTileTextBinding(2, "{{a}}")))
            )
        )
        val rendered = WebTileEngine.renderManifest(
            manifest,
            fetchedBodies = listOf("""{"a":"42"}""", ""),
            tileId = UUID.randomUUID(),
            iconAliasToSlot = emptyMap(),
            previousFingerprints = emptyList(),
            baselineSeeded = true
        )
        assertEquals("42", rendered.pages.single().previewTexts[2])
    }
}
