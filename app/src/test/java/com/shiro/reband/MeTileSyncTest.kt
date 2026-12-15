package com.shiro.reband

import com.shiro.reband.BandMeTileCustom.MeTileCustomConfig
import com.shiro.reband.MeTileSync.Request
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MeTileSyncTest {
    @get:Rule val files = TemporaryFolder()
    private val stock = MeTileCustomConfig(active = false)
    private val applied = MeTileCustomConfig(
        customPos = true, posX = 8, posY = -65, customFont = true, fontSlot = 3,
        customColor = true, clockColorRgb565 = 0x07ff, splitMetric = true, metricX = 225, metricY = -45
    )
    private val draft = applied.copy(posX = 70, hideMetric = true)
    private val cache get() = MeTileCache(files.root, "AA:BB")
    private var sync = MeTileSync()
    private var current = stock
    private var reads = 0
    private val writes = mutableListOf<MeTileCustomConfig>()

    private fun exchange(
        attempt: Long,
        request: Request = Request.Reconnect,
        firmware: String = "2.0.5202.15",
        band: BandClass = BandClass.ENVOY,
        device: MeTileCache = cache,
        read: () -> MeTileCustomConfig = { current },
        write: (MeTileCustomConfig) -> Unit = { current = it }
    ) = sync.exchange(request, attempt, band, firmware, device, { reads++; read() }, { writes += it; write(it) })

    @Test fun rebootRestoresVerifiedLayoutOnceEvenWithUnsentEditsAndNewProcess() {
        exchange(1, Request.Apply(applied))
        cache.writeLayout(draft)
        sync = MeTileSync()
        current = stock
        writes.clear()
        reads = 0
        assertEquals(applied, exchange(1))
        assertNull(exchange(1))
        assertEquals(2, reads)
        assertEquals(listOf(applied), writes)
        assertEquals(draft, cache.readLayout())
        assertEquals(applied, current)
    }

    @Test fun ordinaryReconnectNeverOverwritesAnActiveLayout() {
        cache.writeApplied(applied)
        current = draft
        assertEquals(draft, exchange(1))
        assertEquals(draft, cache.readApplied())
        exchange(2)
        assertTrue(writes.isEmpty())
    }

    @Test fun upgradeLearnsOnlyTheActualBandLayout() {
        cache.writeLayout(draft)
        assertEquals(stock, exchange(1))
        assertNull(cache.readApplied())
        assertTrue(writes.isEmpty())
        current = applied
        exchange(2)
        assertEquals(applied, cache.readApplied())
        current = stock
        assertEquals(applied, exchange(3, Request.Preview))
        assertNull(exchange(3))
        assertEquals(listOf(applied), writes)
        assertEquals(draft, cache.readLayout())
    }

    @Test fun resetOrExplicitStockSyncCancelsRestore() {
        cache.writeApplied(applied)
        exchange(1, Request.Apply(stock))
        assertNull(cache.readApplied())
        exchange(2)
        cache.writeApplied(applied)
        exchange(3, Request.Sync)
        assertNull(cache.readApplied())
        exchange(4)
        assertEquals(listOf(stock), writes)
    }

    @Test fun resetSurvivesLostAcknowledgementOfReadback() {
        cache.writeApplied(applied)
        assertThrows(IllegalStateException::class.java) {
            exchange(1, Request.Apply(stock), read = { error("Disconnected") })
        }
        exchange(2)
        assertEquals(listOf(stock), writes)
    }

    @Test fun noRestorationForOtherBandsOrDamagedCache() {
        cache.writeApplied(applied)
        exchange(1, device = MeTileCache(files.root, "AA:CC"))
        files.root.walk().single { it.extension == "applied" }.writeBytes(ByteArray(20))
        exchange(2)
        assertTrue(writes.isEmpty())
    }

    @Test fun skipUnsupportedHardwareAndRespectFirmwareFeatures() {
        cache.writeApplied(applied)
        assertNull(exchange(1, band = BandClass.CARGO))
        assertNull(exchange(2, firmware = "2.0.5202.0"))
        assertNull(exchange(3, firmware = "2.0.5300.1"))
        assertEquals(0, reads)
        exchange(4, firmware = "2.0.5202.12")
        exchange(5, firmware = "2.0.5202.14")
        assertTrue(writes.isEmpty())
        assertEquals(applied, exchange(6, firmware = "2.0.15.5202"))
    }

    @Test fun olderFirmwareCanRestoreASimpleClockButNotVerticalMovement() {
        val simple = applied.copy(splitMetric = false, posY = 0, metricY = 0)
        cache.writeApplied(simple.copy(posY = -24))
        assertEquals(stock, exchange(1, firmware = "2.0.5202.14"))
        cache.writeApplied(simple)
        assertEquals(simple, exchange(2, firmware = "2.0.5202.2"))
        assertEquals(listOf(simple), writes)
    }

    @Test fun readFailureDoesNotTriggerAWriteAndNextConnectionCanRetry() {
        cache.writeApplied(applied)
        assertThrows(IllegalStateException::class.java) {
            exchange(1, read = { error("No response") })
        }
        assertNull(exchange(1))
        assertTrue(writes.isEmpty())
        assertEquals(applied, exchange(2))
    }

    @Test fun failedOrMismatchedWritesCannotPromoteADraft() {
        cache.writeApplied(applied)
        assertThrows(IllegalStateException::class.java) {
            exchange(1, Request.Apply(draft), write = { error("Write failed") })
        }
        assertThrows(IllegalStateException::class.java) {
            exchange(2, Request.Apply(draft), write = {})
        }
        assertEquals(applied, cache.readApplied())
        assertThrows(IllegalStateException::class.java) { exchange(3, write = {}) }
        assertNull(exchange(3))
        assertEquals(listOf(draft, draft, applied), writes)
    }
}
