package com.shiro.reband

import android.app.Notification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BandNotificationFilterTest {
    @Test fun ongoingCallCanBeForwarded() {
        assertTrue(isForwardableBandNotification(
            Notification.CATEGORY_CALL,
            isOngoing = true,
            flags = Notification.FLAG_FOREGROUND_SERVICE,
            callType = Notification.CallStyle.CALL_TYPE_INCOMING
        ))
    }

    @Test fun activeCallDoesNotRingAgain() {
        assertFalse(isForwardableBandNotification(
            Notification.CATEGORY_CALL,
            isOngoing = true,
            flags = Notification.FLAG_FOREGROUND_SERVICE,
            callType = Notification.CallStyle.CALL_TYPE_ONGOING
        ))
    }

    @Test fun ongoingNonCallStillStaysOnThePhone() {
        assertFalse(isForwardableBandNotification(null, isOngoing = true, flags = 0))
        assertFalse(isForwardableBandNotification(
            null,
            isOngoing = false,
            flags = Notification.FLAG_FOREGROUND_SERVICE
        ))
    }

    @Test fun localOnlyCallStaysOnThePhone() {
        assertFalse(isForwardableBandNotification(
            Notification.CATEGORY_CALL,
            isOngoing = true,
            flags = Notification.FLAG_LOCAL_ONLY
        ))
    }

    @Test fun nonDialerPackagesContainingPhoneAreNotTreatedAsCalls() {
        assertFalse(isDialerOrTelecomPackage("com.phonepe.app"))
        assertFalse(isDialerOrTelecomPackage("com.sony.songpal.headphone"))
        assertFalse(isDialerOrTelecomPackage("com.microsoft.yourphone"))
        assertTrue(isDialerOrTelecomPackage("com.google.android.dialer"))
        assertTrue(isDialerOrTelecomPackage("com.android.server.telecom"))
    }

    @Test fun socialAppsRespectCategoryToggles() {
        assertNull(resolveNotificationTargetTile("com.facebook.katana", forwardMessages = true, forwardEmail = true, forwardFeed = false))
        assertNull(resolveNotificationTargetTile("com.twitter.android", forwardMessages = true, forwardEmail = true, forwardFeed = false))
        assertNull(resolveNotificationTargetTile("com.facebook.orca", forwardMessages = false, forwardEmail = true, forwardFeed = true))
        assertEquals(
            BuiltInTile.Facebook,
            resolveNotificationTargetTile("com.facebook.katana", forwardMessages = false, forwardEmail = false, forwardFeed = true)
        )
        assertEquals(
            BuiltInTile.FacebookMessenger,
            resolveNotificationTargetTile("com.facebook.orca", forwardMessages = true, forwardEmail = false, forwardFeed = false)
        )
    }

    @org.junit.Test fun chatDoesNotDependOnFeedSwitch() {
        org.junit.Assert.assertEquals(BuiltInTile.Messages,
            resolveNotificationTargetTile("com.whatsapp", true, false, false, replyable = true))
        org.junit.Assert.assertNull(resolveNotificationTargetTile("com.whatsapp", false, false, true, replyable = true))
    }
}
