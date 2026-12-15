package com.shiro.reband

import com.shiro.reband.LiveSleepDetector.Signal
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveSleepDetectorTest {
    private val detector = LiveSleepDetector()
    private fun checkAt(minute: Long, hour: Int = 23, steps: Long? = 100L, worn: Boolean? = true, interactive: Boolean = false) =
        detector.observe(minute * 60_000L, hour, worn, steps, interactive)

    @Test fun startOnceAcrossMidnightAndWakeAfterSustainedWalking() {
        for (m in 0L..18L step 2) assertEquals(Signal.QUIET, checkAt(m))
        assertEquals(Signal.START, checkAt(20, hour = 0))
        assertEquals(Signal.MONITORING, checkAt(22, hour = 0, steps = 115))
        assertEquals(Signal.MONITORING, checkAt(24, hour = 0, steps = 115))
        assertEquals(Signal.MONITORING, checkAt(26, hour = 0, steps = 140))
        assertEquals(Signal.STOP, checkAt(28, hour = 0, steps = 152))
        assertEquals(Signal.AWAKE, checkAt(30, hour = 7, steps = 160))
    }

    @Test fun quietDaytimeAndActivePhoneDoNotStart() {
        for (m in 0L..30L step 2) assertEquals(Signal.AWAKE, checkAt(m, hour = 12))
        for (m in 32L..60L step 2) assertEquals(Signal.AWAKE, checkAt(m, interactive = true))
        assertEquals(Signal.QUIET, checkAt(62))
    }

    @Test fun noStartAcrossMissingDataOrRemoval() {
        for (m in 0L..18L step 2) checkAt(m)
        assertEquals(Signal.UNKNOWN, checkAt(20, worn = false))
        assertEquals(Signal.QUIET, checkAt(22))
        assertEquals(Signal.UNKNOWN, checkAt(24, steps = null))
        assertEquals(Signal.QUIET, checkAt(26))
        assertEquals(Signal.UNKNOWN, checkAt(40))
        assertEquals(Signal.QUIET, checkAt(42))
        assertEquals(Signal.UNKNOWN, checkAt(44, steps = 2))
    }

    @Test fun briefPhoneUseBetweenChecksResetsQuietWindow() {
        for (m in 0L..18L step 2) checkAt(m)
        detector.phoneActive()
        assertEquals(Signal.QUIET, checkAt(20))
    }

    @Test fun lossOfContactIsNeverAWakeCommand() {
        for (m in 0L..20L step 2) checkAt(m)
        assertEquals(Signal.UNKNOWN, checkAt(22, worn = null))
        assertEquals(Signal.AWAKE, checkAt(24, hour = 9, steps = 900))
    }
}
