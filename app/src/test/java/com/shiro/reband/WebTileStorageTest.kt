package com.shiro.reband

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class WebTileStorageTest {

    @Test
    fun manifestJsonRoundTripsMultiResourceMultiPageAndTheme() {
        val original = WebTileManifest(
            manifestVersion = 1,
            name = "Multi News",
            description = "Two feeds and two pages",
            version = 2,
            versionString = "2.1",
            author = "Alice",
            organization = "BandLab",
            contactEmail = "alice@example.com",
            tileIcon = mapOf("46" to "icons/tile.png"),
            badgeIcon = mapOf("24" to "icons/badge.png"),
            icons = mapOf("sun" to "icons/sun.png", "rain" to "icons/rain.png"),
            tileTheme = WebTileTheme(
                base = "#7842CF",
                highlight = "#A869F9",
                lowlight = "#6638B0",
                secondary = "#904BF2",
                highContrast = "#8A5FCE",
                muted = "#4B2984"
            ),
            refreshIntervalMinutes = 10, // should clamp to 15 on parse
            resources = listOf(
                WebTileResource(
                    url = "https://example.com/feed.xml",
                    style = WebTileResourceStyle.FEED,
                    content = mapOf("title" to "title", "body" to "description")
                ),
                WebTileResource(
                    url = "https://example.com/status.json",
                    style = WebTileResourceStyle.SIMPLE,
                    content = mapOf("temp" to "$.current.temp")
                )
            ),
            pages = listOf(
                WebTilePage(
                    layout = "MSBand_ScrollingText",
                    condition = "true",
                    textBindings = listOf(
                        WebTileTextBinding(1, "{{title}}"),
                        WebTileTextBinding(2, "{{body}}")
                    )
                ),
                WebTilePage(
                    layout = "MSBand_SingleMetricWithIcon",
                    condition = "{{temp}} != \"\"",
                    textBindings = listOf(
                        WebTileTextBinding(12, "Temp"),
                        WebTileTextBinding(21, "{{temp}}F")
                    ),
                    iconBindings = listOf(
                        WebTileIconBinding(
                            elementId = 11,
                            conditions = listOf(
                                WebTileIconCondition("{{temp}} > 70", "sun"),
                                WebTileIconCondition("true", "rain")
                            )
                        )
                    )
                )
            ),
            notifications = listOf(
                WebTileNotificationRule(
                    condition = "{{temp}} > 90",
                    title = "Heat Alert",
                    body = "Now {{temp}}F"
                )
            )
        )

        val serialized = WebTileStorage.serializeManifestJson(original)
        val parsed = WebTileStorage.parseManifestJson(serialized)

        assertEquals(original.name, parsed.name)
        assertEquals(original.description, parsed.description)
        assertEquals(original.author, parsed.author)
        assertEquals(original.organization, parsed.organization)
        assertEquals(original.tileIcon, parsed.tileIcon)
        assertEquals(original.badgeIcon, parsed.badgeIcon)
        assertEquals(original.icons, parsed.icons)
        assertEquals(original.tileTheme, parsed.tileTheme)
        assertEquals(15, parsed.refreshIntervalMinutes)
        assertEquals(2, parsed.resources.size)
        assertEquals(WebTileResourceStyle.FEED, parsed.resources[0].style)
        assertEquals(WebTileResourceStyle.SIMPLE, parsed.resources[1].style)
        assertEquals(2, parsed.pages.size)
        assertEquals("sun", parsed.pages[1].iconBindings.single().conditions[0].icon)
        assertEquals("Heat Alert", parsed.notifications.single().title)
        assertEquals(0x7842CF, parsed.tileTheme!!.toBandThemeColors().base)
    }

    @Test
    fun exportZipAndImportZipRoundTripIsLosslessAndExcludesMetaCredentials() {
        val tempDir = Files.createTempDirectory("webtile_storage_test").toFile()
        try {
            val storage = WebTileStorage(tempDir)
            val tileId = UUID.randomUUID()
            val fakeIcon = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4)
            val fakeBadge = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 9, 8, 7, 6)

            val manifest = WebTileManifest(
                name = "Private Feed",
                tileIcon = mapOf("46" to "icons/tileIcon.png"),
                badgeIcon = mapOf("24" to "icons/badgeIcon.png"),
                resources = listOf(
                    WebTileResource("https://api.example.com/v1", WebTileResourceStyle.SIMPLE, mapOf("val" to "$.v"))
                ),
                pages = listOf(
                    WebTilePage("MSBand_SingleMetric", "true", listOf(WebTileTextBinding(1, "Metric"), WebTileTextBinding(2, "{{val}}")))
                )
            )
            val meta = WebTileMeta(
                tileId = tileId,
                enabled = true,
                resourceAuth = mapOf(
                    0 to WebTileResourceAuth(
                        basicUser = "secretUser",
                        basicPassword = "superSecretPassword",
                        customHeaders = mapOf("X-Api-Key" to "top-secret-key")
                    )
                )
            )

            storage.save(
                manifest = manifest,
                meta = meta,
                iconFiles = mapOf("icons/tileIcon.png" to fakeIcon, "icons/badgeIcon.png" to fakeBadge)
            )

            val zipBytes = ByteArrayOutputStream().also { storage.exportZip(tileId, it) }.toByteArray()

            // Verify meta.json and secrets are NOT inside exported .webtile archive
            val entryNames = mutableListOf<String>()
            ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
                var e = zis.nextEntry
                while (e != null) {
                    entryNames.add(e.name)
                    val content = zis.readBytes().toString(Charsets.UTF_8)
                    assertFalse(content.contains("superSecretPassword"))
                    assertFalse(content.contains("top-secret-key"))
                    e = zis.nextEntry
                }
            }
            assertTrue("manifest.json" in entryNames)
            assertFalse("meta.json" in entryNames)

            val imported = WebTileStorage.importZip(ByteArrayInputStream(zipBytes))
            assertEquals("Private Feed", imported.manifest.name)
            assertArrayEquals(fakeIcon, imported.extractedFiles["icons/tileIcon.png"])
            assertArrayEquals(fakeBadge, imported.extractedFiles["icons/badgeIcon.png"])
            assertTrue(imported.warnings.isEmpty())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun importZipRejectsZipSlipPathTraversal() {
        val maliciousZip = buildZip(
            mapOf(
                "manifest.json" to """{"manifestVersion":1,"name":"Bad"}""".toByteArray(),
                "../evil.txt" to "pwned".toByteArray()
            )
        )
        assertThrows(IllegalArgumentException::class.java) {
            WebTileStorage.importZip(ByteArrayInputStream(maliciousZip))
        }
    }

    @Test
    fun importZipRejectsExcessiveEntriesAndOversizedExpansion() {
        val manyEntries = (0..65).associate { "file_$it.txt" to "x".toByteArray() } +
            ("manifest.json" to """{"manifestVersion":1,"name":"TooMany"}""".toByteArray())
        assertThrows(IllegalArgumentException::class.java) {
            WebTileStorage.importZip(ByteArrayInputStream(buildZip(manyEntries)))
        }

        val hugePayload = ByteArray(5 * 1024 * 1024 + 1024) { 0x41 }
        val hugeZip = buildZip(
            mapOf(
                "manifest.json" to """{"manifestVersion":1,"name":"Huge"}""".toByteArray(),
                "icons/huge.png" to hugePayload
            )
        )
        assertThrows(IllegalArgumentException::class.java) {
            WebTileStorage.importZip(ByteArrayInputStream(hugeZip))
        }
    }

    @Test
    fun importZipWarnsWhenBadgeIconOrReferencedIconMissing() {
        val manifestJson = """
            {
              "manifestVersion": 1,
              "name": "Legacy Tile",
              "tileIcon": { "48": "icons/tile.png" },
              "resources": [{ "url": "http://legacy.example.com/rss", "style": "Feed", "content": {"t": "title"} }],
              "pages": [{ "layout": "MSBand_ScrollingText", "textBindings": [{"elementId": 1, "value": "{{t}}"}] }]
            }
        """.trimIndent()
        val zip = buildZip(mapOf("manifest.json" to manifestJson.toByteArray()))
        val imported = WebTileStorage.importZip(ByteArrayInputStream(zip))
        assertEquals("Legacy Tile", imported.manifest.name)
        assertNotNull(imported.manifest.primaryTileIconPath())
        assertTrue(imported.warnings.any { it.contains("icon", ignoreCase = true) })
        assertTrue(imported.warnings.any { it.contains("HTTP", ignoreCase = true) })
    }

    private fun buildZip(entries: Map<String, ByteArray>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zos ->
            entries.forEach { (name, bytes) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return bos.toByteArray()
    }
}
