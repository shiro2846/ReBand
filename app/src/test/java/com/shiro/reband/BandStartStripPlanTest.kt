package com.shiro.reband

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class BandStartStripPlanTest {
    @Test
    fun removingBikeGolfAndHikeUnregistersThemBeforeWritingTheStrip() {
        // The 12 -> 9 transition recorded in the supplied Pixel logcat.
        val kept = listOf(BuiltInTile.Messages, BuiltInTile.Calls, BuiltInTile.Run,
            BuiltInTile.Sleep, BuiltInTile.Exercise, BuiltInTile.Alarm,
            BuiltInTile.Calendar, BuiltInTile.GuidedWorkout, BuiltInTile.UV).map { it.uuid }
        val removed = listOf(BuiltInTile.Bike.uuid, BuiltInTile.Golf.uuid, BuiltInTile.Hike.uuid)
        val plan = BandStartStripPlan.create(kept + removed, kept, (kept + removed).toSet())

        assertEquals(removed, plan.removeIds)
        assertTrue(plan.registerDefaultIds.isEmpty())
        assertTrue(plan.registerCustomIds.isEmpty())
    }

    @Test
    fun reEnablingFirmwareDefaultsRegistersThemWithoutUploadedIcons() {
        val sms = BuiltInTile.Messages.uuid
        val restored = listOf(BuiltInTile.Bike.uuid, BuiltInTile.Golf.uuid, BuiltInTile.Hike.uuid)
        val plan = BandStartStripPlan.create(listOf(sms), listOf(sms) + restored,
            (listOf(sms) + restored).toSet())

        assertEquals(restored, plan.registerDefaultIds)
        assertTrue(plan.registerCustomIds.isEmpty())
        assertTrue(plan.removeIds.isEmpty())
    }

    @Test
    fun firmwareInventoryRatherThanCatalogDecidesRegistrationType() {
        val futureDefault = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val stockAbsentFromDefaults = BuiltInTile.Cortana.uuid
        val plan = BandStartStripPlan.create(emptyList(), listOf(futureDefault, stockAbsentFromDefaults),
            setOf(futureDefault))

        assertEquals(listOf(futureDefault), plan.registerDefaultIds)
        assertEquals(listOf(stockAbsentFromDefaults), plan.registerCustomIds)
    }

    @Test
    fun reorderPreservesRegistrationsAndExistingCustomTilesCanUpdateIcons() {
        val custom = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
        val sms = BuiltInTile.Messages.uuid
        val plan = BandStartStripPlan.create(listOf(sms, custom), listOf(custom, sms), setOf(sms))

        assertTrue(plan.removeIds.isEmpty())
        assertTrue(plan.registerDefaultIds.isEmpty())
        assertTrue(plan.registerCustomIds.isEmpty())
        assertEquals(listOf(custom), plan.updateCustomIds)
    }
}
