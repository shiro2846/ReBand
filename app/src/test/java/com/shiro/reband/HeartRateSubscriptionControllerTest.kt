package com.shiro.reband

import org.junit.Assert.*
import org.junit.Test

class HeartRateSubscriptionControllerTest {
    @Test fun rejectedStartCanBeRetriedOnTheSameConnection() {
        val commands = mutableListOf<String>()
        val controller = controller(commands)
        controller.onInitializationComplete()
        controller.setHealthEnabled(true)
        controller.onSubscriptionStartRejected()
        controller.setHealthEnabled(true)
        assertEquals(listOf("subscribe", "subscribe"), commands)
    }

    @Test fun captureWaitsForInitializationAndRepeatedEnableDoesNotResubscribe() {
        val commands = mutableListOf<String>()
        val controller = controller(commands)
        assertFalse(controller.isRequested)
        controller.setSleepEnabled(true)
        assertTrue(controller.isRequested)
        assertTrue(commands.isEmpty())
        controller.onInitializationComplete()
        controller.setSleepEnabled(true)
        controller.onInitializationComplete()
        assertEquals(listOf("subscribe"), commands)
        controller.setSleepEnabled(false)
        assertFalse(controller.isRequested)
        assertEquals(listOf("subscribe", "unsubscribe"), commands)
    }

    @Test fun eitherConsumerKeepsTheSubscriptionUntilBothReleaseIt() {
        for (sleepFirst in listOf(true, false)) {
            val commands = mutableListOf<String>()
            val controller = controller(commands)
            controller.onInitializationComplete()
            if (sleepFirst) controller.setSleepEnabled(true) else controller.setHealthEnabled(true)
            controller.setSleepEnabled(true)
            controller.setHealthEnabled(true)
            if (sleepFirst) controller.setSleepEnabled(false) else controller.setHealthEnabled(false)
            assertTrue(controller.isRequested)
            assertEquals(listOf("subscribe"), commands)
            controller.setSleepEnabled(false)
            controller.setHealthEnabled(false)
            assertFalse(controller.isRequested)
            assertEquals(listOf("subscribe", "unsubscribe"), commands)
        }
    }

    @Test fun reconnectionRetainsRequestsButWaitsForInitializationBeforeRestoring() {
        val commands = mutableListOf<String>()
        val controller = controller(commands)
        controller.onInitializationComplete()
        controller.setSleepEnabled(true)
        controller.onConnectionReset()
        assertTrue(controller.isRequested)
        assertEquals(listOf("subscribe"), commands)
        controller.setHealthEnabled(true)
        controller.setSleepEnabled(false)
        assertEquals(listOf("subscribe"), commands)
        controller.onInitializationComplete()
        assertEquals(listOf("subscribe", "subscribe"), commands)
        controller.setHealthEnabled(false)
        assertEquals(listOf("subscribe", "subscribe", "unsubscribe"), commands)
    }

    @Test fun disablingWhileDisconnectedDoesNotSendCommandsOrRestoreCancelledCapture() {
        val commands = mutableListOf<String>()
        val controller = controller(commands)
        controller.onInitializationComplete()
        controller.setSleepEnabled(true)
        controller.onConnectionReset()
        controller.onConnectionReset()
        controller.setSleepEnabled(false)
        assertFalse(controller.isRequested)
        controller.onInitializationComplete()
        assertEquals(listOf("subscribe"), commands)
    }

    @Test fun checkInSubscribesBrieflyAndResetsOnConnectionLossWithoutAffectingLiveFlag() {
        val commands = mutableListOf<String>()
        val controller = controller(commands)
        controller.onInitializationComplete()

        controller.setCheckInActive(true)
        assertTrue(controller.isRequested)
        assertFalse(controller.isLiveStreamRequested)
        assertEquals(listOf("subscribe"), commands)

        controller.setCheckInActive(false)
        assertFalse(controller.isRequested)
        assertEquals(listOf("subscribe", "unsubscribe"), commands)

        // Check-in ending does not disturb an active manual Health live stream
        controller.setHealthEnabled(true)
        controller.setCheckInActive(true)
        controller.setCheckInActive(false)
        assertTrue(controller.isRequested)
        assertTrue(controller.isLiveStreamRequested)
        assertEquals(listOf("subscribe", "unsubscribe", "subscribe"), commands)

        // Connection reset clears transient check-in so reconnect doesn't stay stuck on
        controller.setHealthEnabled(false)
        controller.setCheckInActive(true)
        controller.onConnectionReset()
        assertFalse(controller.isRequested)
        controller.onInitializationComplete()
        assertEquals(listOf("subscribe", "unsubscribe", "subscribe", "unsubscribe", "subscribe"), commands)
    }

    @Test fun checkInModeMigratesLegacySleepCaptureToPeriodicTenMinutes() {
        assertEquals(
            HeartRateCheckInMode.EVERY_10_MIN,
            HeartRateCheckInMode.fromId(id = null, legacySleepCaptureEnabled = true)
        )
        assertEquals(
            HeartRateCheckInMode.OFF,
            HeartRateCheckInMode.fromId(id = null, legacySleepCaptureEnabled = false)
        )
        assertEquals(
            HeartRateCheckInMode.EVERY_15_MIN,
            HeartRateCheckInMode.fromId(id = "15m", legacySleepCaptureEnabled = true)
        )
        assertEquals(
            HeartRateCheckInMode.CONTINUOUS,
            HeartRateCheckInMode.fromId(id = "continuous", legacySleepCaptureEnabled = false)
        )
    }

    private fun controller(commands: MutableList<String>) = HeartRateSubscriptionController(
        subscribe = { commands.add("subscribe") },
        unsubscribe = { commands.add("unsubscribe") }
    )
}
