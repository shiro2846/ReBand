/**
 * Microsoft Band 2 — Vibration Patterns
 * =====================================
 * Ported from msband-py: src/msband/static/vibration.py
 *
 * Each entry maps to an 8-bit vibration type ID sent via the
 * Haptic_PlayVibrationStream command (Facility=0x9A, Code=0).
 *
 * Usage:
 *   bandClient.sendCommand(BandCommands.HapticPlayVibrationStream, mapOf("pattern" to BandVibration.Pattern.AlertAlarm.code))
 */
package com.shiro.reband


/**
 * All known predefined vibration patterns on the Microsoft Band 2.
 *
 * These are NOT arbitrary waveforms — each is a fixed sequence burned into
 * firmware. They can only be triggered by ID, not programmed freely.
 *
 * Categories:
 *   0x00–0x06  System / power events
 *   0x07–0x0F  Toast notifications (text, social, weather, finance, sports)
 *   0x10–0x13  Alerts (call, alarm, timer, calendar)
 *   0x14–0x16  Voice (listen, done, alert)
 *   0x17–0x1D  Exercise / workout
 *   0x1E–0x22  Misc (pulses, sudden buzz, snapback, fanfare)
 *
 * Source: src/msband/static/vibration.py + Band SDK constants
 */
object BandVibration {

    /**
     * Vibration pattern IDs accepted by Haptic_PlayVibrationStream.
     * Each enum entry's `code` is the byte value sent to the Band.
     */
    enum class Pattern(val code: Int, val description: String) {

        // ─── System / Power ──────────────────────────────────────────────────

        /** Gentle double-pulse while charging */
        SystemBatteryCharging(0x00, "Battery charging — two gentle pulses"),

        /** Single long buzz when battery reaches 100% */
        SystemBatteryFull(0x01, "Battery full — single long buzz"),

        /** Rapid repeating pulse to warn battery is low */
        SystemBatteryLow(0x02, "Battery low — rapid repeating pulse"),

        /** Urgent repeated buzz when battery is critically low */
        SystemBatteryCritical(0x03, "Battery critical — urgent repeated buzz"),

        /** Smooth ramp-down used during device shutdown */
        SystemShutDown(0x04, "System shutdown — smooth ramp-down"),

        /** Rising tone used during device startup */
        SystemStartUp(0x05, "System startup — rising tone"),

        /** Single short click for button presses */
        SystemButtonFeedback(0x06, "Button press — single short click"),


        // ─── Toast Notifications ─────────────────────────────────────────────

        /** Short single tone for incoming text messages */
        ToastTextMessage(0x07, "Text message — short single tone"),

        /** Double-tone pattern for missed calls */
        ToastMissedCall(0x08, "Missed call — double-tone"),

        /** Distinctive pattern for new voicemails */
        ToastVoiceMail(0x09, "Voicemail — distinctive pattern"),

        /** Social notification buzz for Facebook */
        ToastFacebook(0x0A, "Facebook notification"),

        /** Social notification buzz for Twitter/X */
        ToastTwitter(0x0B, "Twitter/X notification"),

        /** Me tile insight notification */
        ToastMeInsights(0x0C, "Me tile insights"),

        /** Weather alert notification */
        ToastWeather(0x0D, "Weather alert"),

        /** Finance/Stock ticker notification */
        ToastFinance(0x0E, "Finance notification"),

        /** Sports score update notification */
        ToastSports(0x0F, "Sports notification"),


        // ─── Alerts ─────────────────────────────────────────────────────────

        /** Strong repeating pattern for incoming phone calls */
        AlertIncomingCall(0x10, "Incoming call — strong repeating"),

        /** Long alarm-style buzz */
        AlertAlarm(0x11, "Alarm — long alarm-style buzz"),

        /** Medium repeating buzz for timer completion */
        AlertTimer(0x12, "Timer — medium repeating buzz"),

        /** Calendar event reminder buzz */
        AlertCalendar(0x13, "Calendar — calendar event reminder"),


        // ─── Voice ──────────────────────────────────────────────────────────

        /** Short pulse to indicate voice is listening/recording */
        VoiceListen(0x14, "Voice listening — short pulse"),

        /** Confimation buzz when voice action completes */
        VoiceDone(0x15, "Voice done — confirmation buzz"),

        /** Alert tone for voice notifications */
        VoiceAlert(0x16, "Voice alert"),

        /** Second voice alert variant */
        VoiceAlert2(0x20, "Voice alert 2"),


        // ─── Exercise / Workout ─────────────────────────────────────────────

        /** Quick buzz at each GPS lap marker */
        ExerciseRunLap(0x17, "Run lap marker — quick buzz"),

        /** Single confirmation buzz when GPS lock is acquired */
        ExerciseRunGpsLock(0x18, "GPS lock acquired — single confirmation"),

        /** Warning buzz if GPS signal is lost during run */
        ExerciseRunGpsError(0x19, "GPS error — warning buzz"),

        /** Periodic buzz to keep pace during workout without screen */
        ExerciseWorkoutTimer(0x1A, "Workout timer — periodic pace buzz"),

        /** Gentle buzz to start next exercise in guided workout */
        ExerciseGuidedWorkoutTimer(0x1B, "Guided workout timer"),

        /** Celebratory pattern when guided workout completes */
        ExerciseGuidedWorkoutComplete(0x1C, "Guided workout complete — celebratory"),

        /** High-energy buzz between circuit sets */
        ExerciseGuidedWorkoutCircuitComplete(0x1D, "Circuit complete — high-energy"),


        // ─── Unofficial / Undefined (0x1E+) ─────────────────────────────────
        // WARNING: The Band 2 firmware only defines haptic patterns for codes 0x00..0x1D.
        // Codes beyond this range are accepted by the haptic driver but produce undefined behaviour.

        /** Configurable multi-pulse sequence (args may control count) — UNOFFICIAL */
        @Deprecated("Outside official AdminVibrationType range (0x00..0x1D); firmware behaviour undefined")
        Pulses(0x1E, "Generic pulses — configurable (UNOFFICIAL)"),

        /** Single sharp sudden buzz — UNOFFICIAL */
        @Deprecated("Outside official AdminVibrationType range (0x00..0x1D); firmware behaviour undefined")
        SuddenBuzz(0x1F, "Sudden buzz — single sharp burst (UNOFFICIAL)"),

        /** Quick snap-back recoil effect — UNOFFICIAL */
        @Deprecated("Outside official AdminVibrationType range (0x00..0x1D); firmware behaviour undefined")
        SnapBack(0x21, "Snapback — quick recoil (UNOFFICIAL)"),

        /** Celebratory multi-tone fanfare — UNOFFICIAL */
        @Deprecated("Outside official AdminVibrationType range (0x00..0x1D); firmware behaviour undefined")
        Fanfare(0x22, "Fanfare — celebratory multi-tone (UNOFFICIAL)");


        companion object {
            private val byCode = entries.associateBy { it.code }

            /** Look up a pattern by its numeric code */
            fun fromCode(code: Int): Pattern? = byCode[code]

            /** All patterns with their hex code for logging */
            fun allPatterns(): List<Pattern> = entries.toList()
        }
    }


    /**
     * Convenience methods for common use cases.
     * Use these instead of raw Pattern values in app code.
     */
    object Common {

        /** Short confirmation feedback for UI interactions */
        val confirm = Pattern.SystemButtonFeedback

        /** Strong alert for phone calls */
        val incomingCall = Pattern.AlertIncomingCall

        /** Alarm wake-up pattern */
        val alarm = Pattern.AlertAlarm

        /** Gentle reminder for calendar events */
        val calendarReminder = Pattern.AlertTimer

        /** Text message notification */
        val textMessage = Pattern.ToastTextMessage

        /** Battery full — user unplugged cable */
        val batteryFull = Pattern.SystemBatteryFull

        /** Battery critical — user should charge */
        val batteryLow = Pattern.SystemBatteryLow

        /** Workout lap marker */
        val workoutLap = Pattern.ExerciseRunLap

        /** Workout complete */
        val workoutComplete = Pattern.ExerciseGuidedWorkoutComplete
    }
}
