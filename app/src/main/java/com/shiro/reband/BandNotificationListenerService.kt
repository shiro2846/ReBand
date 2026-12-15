package com.shiro.reband

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow


internal fun isForwardableBandNotification(
    category: String?,
    isOngoing: Boolean,
    flags: Int,
    callType: Int = Notification.CallStyle.CALL_TYPE_UNKNOWN
): Boolean {
    if ((flags and Notification.FLAG_LOCAL_ONLY) != 0) return false
    if (category == Notification.CATEGORY_CALL) return callType != Notification.CallStyle.CALL_TYPE_ONGOING
    return !isOngoing && (flags and Notification.FLAG_FOREGROUND_SERVICE) == 0
}

private val KNOWN_DIALER_PACKAGES = setOf(
    "com.android.dialer",
    "com.android.incallui",
    "com.android.phone",
    "com.android.server.telecom",
    "com.google.android.dialer",
    "com.samsung.android.dialer",
    "com.samsung.android.incallui",
    "com.oneplus.dialer",
    "com.miui.phone"
)

internal fun isDialerOrTelecomPackage(pkg: String): Boolean {
    val lower = pkg.lowercase()
    return lower in KNOWN_DIALER_PACKAGES || lower.endsWith(".dialer") || lower.endsWith(".telecom")
}

internal fun resolveNotificationTargetTile(
    packageName: String,
    forwardMessages: Boolean,
    forwardEmail: Boolean,
    forwardFeed: Boolean,
    replyable: Boolean = false
): BuiltInTile? {
    val lower = packageName.lowercase()

    if (lower.contains("messaging") ||
        lower.contains("mms") ||
        lower == "com.google.android.apps.messaging" ||
        lower == "com.samsung.android.messaging" ||
        lower == "org.thoughtcrime.securesms"
    ) {
        return if (forwardMessages) BuiltInTile.Messages else null
    }

    if (lower == "com.google.android.gm" ||
        lower == "com.microsoft.office.outlook" ||
        lower.contains("email") ||
        lower.contains("mail")
    ) {
        return if (forwardEmail) BuiltInTile.Mail else null
    }

    return when (lower) {
        "com.facebook.orca" -> if (forwardMessages) BuiltInTile.FacebookMessenger else null
        "com.facebook.katana" -> if (forwardFeed) BuiltInTile.Facebook else null
        "com.twitter.android" -> if (forwardFeed) BuiltInTile.Twitter else null
        else -> when {
            replyable -> if (forwardMessages) BuiltInTile.Messages else null
            forwardFeed -> BuiltInTile.Feed
            else -> null
        }
    }
}

/**
 * Microsoft Band 2 — System Notification Listener Service
 * ========================================================
 * Listens to incoming Android notifications and forwards them to the paired Microsoft Band 2.
 *
 * Implements the architecture reverse-engineered from the original Microsoft Health app:
 *   - Filters out local-only notifications and ongoing non-call notifications
 *   - Deduplicates identical bursts within a 2.5-second threshold
 *   - Routes SMS, Mail, and Social notifications to dedicated Band tiles
 *   - Routes all other third-party app notifications (WhatsApp, Telegram, Discord, Slack, etc.)
 *     to the official Notification Center / Feed tile (UUID: 4076b009-0455-4af7-a705-6d4acd45a556)
 *   - Uses NotificationPBMessageType.Messaging (101) so items are added to the tile's inbox
 *     and trigger an immediate haptic alert dialog.
 */
class BandNotificationListenerService : NotificationListenerService() {

    companion object {
        private const val TAG = "BandNotifListener"

        const val PREFS_NAME = "band_notification_prefs"
        const val PREF_NOTIFICATIONS_ENABLED = "notifications_enabled"
        const val PREF_FORWARD_CALLS = "forward_calls"
        const val PREF_FORWARD_MESSAGES = "forward_messages"
        const val PREF_FORWARD_EMAIL = "forward_email"
        const val PREF_FORWARD_FEED = "forward_feed"
        const val PREF_SHOW_DIALOG = "dialog_popup"
        const val PREF_BLOCKED_PACKAGES = "blocked_packages"

        private const val DEDUPLICATION_WINDOW_MS = 2500L

        // Bounded LRU deduplication cache (holds up to 32 recent notification signatures)
        private val recentNotificationTimestamps = object : LinkedHashMap<String, Long>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean {
                return size > 32
            }
        }

        data class DirectReplyTarget(
            val threadId: Int,
            val pendingIntent: PendingIntent,
            val remoteInput: RemoteInput,
            val address: String,
            val notificationKey: String,
            val packageName: String,
            val timestampMillis: Long = System.currentTimeMillis()
        )

        // Reserve IDs before publishing them. A restart discards the unused portion of a block.
        private var nextId = 0
        private var endId = 0
        @Synchronized private fun reserveId(context: Context): Int? {
            if (nextId == endId) {
                val state = context.getSharedPreferences("reply_sequence", Context.MODE_PRIVATE)
                val first = state.getInt("next", java.security.SecureRandom().nextInt(1 shl 29) + (1 shl 29))
                if (first <= 0 || first > Int.MAX_VALUE - 256) return null
                if (!state.edit().putInt("next", first + 256).commit()) return null
                nextId = first
                endId = first + 256
            }
            return nextId++
        }

        fun clearReplyTargets() = synchronized(replyTargets) { replyTargets.clear() }

        private val replyTargets = object : LinkedHashMap<Int, DirectReplyTarget>(24, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, DirectReplyTarget>?): Boolean {
                return size > 24
            }
        }

        /**
         * Dispatches a Band Quick Reply message using Android's Notification RemoteInput direct reply API.
         * Works across Google Messages (SMS/RCS), WhatsApp, Signal, Telegram, Messenger, Discord, etc.
         */
        fun sendDirectReply(context: Context, threadId: Int, replyMessage: String): Result<String> {
            val clean = replyMessage.trim()
            if (clean.isBlank()) {
                return Result.failure(IllegalArgumentException("Empty quick reply message"))
            }
            val target = synchronized(replyTargets) { replyTargets.remove(threadId) }
                ?.takeIf { it.address == BandBleService.instance?.lastConnectedAddress &&
                    System.currentTimeMillis() - it.timestampMillis in 0L..3_600_000L }
                ?: return Result.failure(IllegalStateException("No active reply session for thread #$threadId"))
            return try {
                val replyIntent = Intent()
                val bundle = Bundle().apply {
                    putCharSequence(target.remoteInput.resultKey, clean)
                }
                RemoteInput.addResultsToIntent(arrayOf(target.remoteInput), replyIntent, bundle)
                target.pendingIntent.send(context, 0, replyIntent)
                Result.success("Reply sent")
            } catch (e: Exception) {
                Log.e(TAG, "Failed dispatching Band Quick Reply: ${e.message}", e)
                Result.failure(e)
            }
        }

        private val _isServiceConnected = MutableStateFlow(false)
        val isServiceConnected = _isServiceConnected.asStateFlow()

        /**
         * Checks whether Android Notification Access permission is currently granted to this app.
         */
        fun isNotificationAccessGranted(context: Context): Boolean {
            val enabledPackages = NotificationManagerCompat.getEnabledListenerPackages(context)
            return enabledPackages.contains(context.packageName)
        }

        /**
         * Returns an intent to launch Android's Notification Access settings page.
         */
        fun getNotificationAccessSettingsIntent(): Intent {
            return Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        fun getPrefs(context: Context): SharedPreferences {
            return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        _isServiceConnected.value = true
        BandMediaManager.refreshActiveSession()
        Log.i(TAG, "NotificationListenerService connected and active")
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        clearReplyTargets()
        _isServiceConnected.value = false
        Log.i(TAG, "NotificationListenerService disconnected")
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn != null) synchronized(replyTargets) {
            replyTargets.entries.removeAll { it.value.notificationKey == sbn.key }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        if (sbn == null) return

        val prefs = getPrefs(applicationContext)
        if (!prefs.getBoolean(PREF_NOTIFICATIONS_ENABLED, true)) return

        val pkgName = sbn.packageName ?: ""
        // Do not forward our own notifications to avoid echo loops
        if (pkgName == packageName) return

        val notification = sbn.notification ?: return
        val extras = notification.extras ?: return
        val callStyleType = extras.getInt(Notification.EXTRA_CALL_TYPE, Notification.CallStyle.CALL_TYPE_UNKNOWN)
        if (!isForwardableBandNotification(notification.category, sbn.isOngoing, notification.flags, callStyleType)) return

        // Check user blocked apps list
        val blockedPackages = prefs.getStringSet(PREF_BLOCKED_PACKAGES, emptySet()) ?: emptySet()
        if (blockedPackages.contains(pkgName)) return

        // Verify Band is connected over RFCOMM
        val client = BandBleService.instance?.getBleClient()
        if (client == null || !client.isConnected || !client.isRfcommConnected) {
            return
        }

        // ── 1. Phone Call Handling ───────────────────────────────────────────
        val isCallCategory = notification.category == Notification.CATEGORY_CALL ||
                notification.category == Notification.CATEGORY_MISSED_CALL ||
                isDialerOrTelecomPackage(pkgName)

        if (isCallCategory) {
            if (!prefs.getBoolean(PREF_FORWARD_CALLS, true)) return
            val callerName = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
                ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
                ?: "Incoming Call"

            val callType = if (notification.category == Notification.CATEGORY_MISSED_CALL) {
                BandCallNotification.CallNotificationType.Missed
            } else {
                BandCallNotification.CallNotificationType.Incoming
            }

            Log.i(TAG, "Forwarding call notification ($callType) from $pkgName for: $callerName")
            client.sendCallNotification(callerName = callerName, type = callType)
            return
        }

        // ── 2. Text Content Extraction ───────────────────────────────────────
        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() ?: ""
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
        val textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)

        val rawBody = when {
            !bigText.isNullOrBlank() -> bigText
            !text.isNullOrBlank() -> text
            !textLines.isNullOrEmpty() -> textLines.filterNotNull().joinToString("\n")
            else -> extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim() ?: ""
        }

        if (rawTitle.isBlank() && rawBody.isBlank()) return

        // ── 3. Deduplication Check ───────────────────────────────────────────
        val now = System.currentTimeMillis()
        val notifKey = "$pkgName|$rawTitle|$rawBody"
        synchronized(recentNotificationTimestamps) {
            val lastTime = recentNotificationTimestamps[notifKey]
            if (lastTime != null && (now - lastTime < DEDUPLICATION_WINDOW_MS)) {
                Log.d(TAG, "Suppressed duplicate notification from $pkgName within threshold")
                return
            }
            recentNotificationTimestamps[notifKey] = now
        }

        // ── 4. Target Tile Resolution ────────────────────────────────────────
        // Detect Android inline direct-reply RemoteInput (standard actions + WearableExtender actions)
        // so Band Quick Replies and Voice Dictation Replies work across SMS, WhatsApp, Discord, Telegram, Signal, etc.
        val allActions = buildList {
            notification.actions?.let { addAll(it) }
            runCatching { Notification.WearableExtender(notification).actions }.getOrNull()?.let { addAll(it) }
        }
        val replyAction = allActions.firstOrNull { action ->
            action.actionIntent != null && action.remoteInputs?.any { it.allowFreeFormInput } == true
        }
        val remoteInput = replyAction?.remoteInputs?.firstOrNull { it.allowFreeFormInput }
        val targetTile = resolveTargetTile(pkgName, prefs, remoteInput != null)
        if (targetTile == null) {
            Log.d(TAG, "Notification category disabled in preferences for package: $pkgName")
            return
        }

        // For the Notification Center (Feed) tile, prepend the application name if helpful
        val title = if (targetTile == BuiltInTile.Feed && rawTitle.isNotBlank()) {
            val appLabel = getAppLabel(pkgName)
            if (appLabel.isNotBlank() && !rawTitle.startsWith(appLabel, ignoreCase = true)) {
                "$appLabel: $rawTitle"
            } else {
                rawTitle
            }
        } else {
            rawTitle.ifBlank { getAppLabel(pkgName).ifBlank { "Notification" } }
        }

        val showDialog = prefs.getBoolean(PREF_SHOW_DIALOG, true)
        val flags = if (showDialog) {
            BandNotificationBuilder.Flags.FORCE_DIALOG
        } else {
            BandNotificationBuilder.Flags.UNMODIFIED
        }

        val address = BandBleService.instance?.lastConnectedAddress
        val tid = if (address != null && remoteInput != null && targetTile != BuiltInTile.Feed)
            reserveId(applicationContext) else null
        val assignedThreadId = if (replyAction != null && remoteInput != null && tid != null && address != null) {
            synchronized(replyTargets) {
                replyTargets[tid] = DirectReplyTarget(
                    threadId = tid,
                    pendingIntent = replyAction.actionIntent,
                    remoteInput = remoteInput,
                    address = address,
                    notificationKey = sbn.key,
                    packageName = pkgName,
                    timestampMillis = now
                )
            }
            tid
        } else null

        client.sendTileMessage(
            title = title,
            body = rawBody,
            targetTile = targetTile,
            timestampEpochMillis = now,
            flags = flags,
            threadId = assignedThreadId,
            enableQuickReply = assignedThreadId != null
        )
    }

    private fun resolveTargetTile(packageName: String, prefs: SharedPreferences, replyable: Boolean): BuiltInTile? =
        resolveNotificationTargetTile(
            packageName = packageName,
            replyable = replyable,
            forwardMessages = prefs.getBoolean(PREF_FORWARD_MESSAGES, true),
            forwardEmail = prefs.getBoolean(PREF_FORWARD_EMAIL, true),
            forwardFeed = prefs.getBoolean(PREF_FORWARD_FEED, true)
        )

    private fun getAppLabel(packageName: String): String {
        return try {
            val pm = packageManager
            val info = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            packageName.substringAfterLast('.').replaceFirstChar { it.uppercase() }
        }
    }
}
