package com.shiro.reband

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.provider.CalendarContract
import android.util.Log
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

data class BandLiveTilesSettings(
    val weatherEnabled: Boolean = true,
    val weatherUseGps: Boolean = true,
    val weatherLocationName: String = "",
    val weatherLatitude: Double? = null,
    val weatherLongitude: Double? = null,
    val calendarEnabled: Boolean = true,
    val calendarLookaheadDays: Int = 7,
    val callQuickReplies: List<String> = DEFAULT_CALL_QUICK_REPLIES,
    val smsQuickReplies: List<String> = DEFAULT_SMS_QUICK_REPLIES,
    val lastWeatherSyncMillis: Long = 0L,
    val lastWeatherSummary: String = "",
    val lastCalendarSyncMillis: Long = 0L,
    val lastCalendarCount: Int = 0
) {
    companion object {
        val DEFAULT_CALL_QUICK_REPLIES = listOf(
            "I'll call you right back.",
            "Can't talk now, text me?",
            "In a meeting right now.",
            "On my way!"
        )
        val DEFAULT_SMS_QUICK_REPLIES = listOf(
            "Yes",
            "No",
            "On my way!",
            "I'll get back to you soon."
        )
    }
}

object BandLiveTilesPreferences {
    private const val PREFS_NAME = "band_live_tiles_prefs"

    private const val KEY_WEATHER_ENABLED = "weather_enabled"
    private const val KEY_WEATHER_USE_GPS = "weather_use_gps"
    private const val KEY_WEATHER_LOCATION = "weather_location"
    private const val KEY_WEATHER_LAT = "weather_lat"
    private const val KEY_WEATHER_LON = "weather_lon"
    private const val KEY_CALENDAR_ENABLED = "calendar_enabled"
    private const val KEY_CALENDAR_DAYS = "calendar_days"
    private const val KEY_LAST_WEATHER_SYNC = "last_weather_sync"
    private const val KEY_LAST_WEATHER_SUMMARY = "last_weather_summary"
    private const val KEY_LAST_CALENDAR_SYNC = "last_calendar_sync"
    private const val KEY_LAST_CALENDAR_COUNT = "last_calendar_count"

    fun load(context: Context): BandLiveTilesSettings {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val latStr = prefs.getString(KEY_WEATHER_LAT, null)
        val lonStr = prefs.getString(KEY_WEATHER_LON, null)
        val callReplies = (0 until 4).map { idx ->
            prefs.getString("call_reply_$idx", BandLiveTilesSettings.DEFAULT_CALL_QUICK_REPLIES[idx])
                ?: BandLiveTilesSettings.DEFAULT_CALL_QUICK_REPLIES[idx]
        }
        val smsReplies = (0 until 4).map { idx ->
            prefs.getString("sms_reply_$idx", BandLiveTilesSettings.DEFAULT_SMS_QUICK_REPLIES[idx])
                ?: BandLiveTilesSettings.DEFAULT_SMS_QUICK_REPLIES[idx]
        }
        return BandLiveTilesSettings(
            weatherEnabled = prefs.getBoolean(KEY_WEATHER_ENABLED, true),
            weatherUseGps = prefs.getBoolean(KEY_WEATHER_USE_GPS, true),
            weatherLocationName = prefs.getString(KEY_WEATHER_LOCATION, "") ?: "",
            weatherLatitude = latStr?.toDoubleOrNull(),
            weatherLongitude = lonStr?.toDoubleOrNull(),
            calendarEnabled = prefs.getBoolean(KEY_CALENDAR_ENABLED, true),
            calendarLookaheadDays = prefs.getInt(KEY_CALENDAR_DAYS, 7).coerceIn(1, 14),
            callQuickReplies = callReplies,
            smsQuickReplies = smsReplies,
            lastWeatherSyncMillis = prefs.getLong(KEY_LAST_WEATHER_SYNC, 0L),
            lastWeatherSummary = prefs.getString(KEY_LAST_WEATHER_SUMMARY, "") ?: "",
            lastCalendarSyncMillis = prefs.getLong(KEY_LAST_CALENDAR_SYNC, 0L),
            lastCalendarCount = prefs.getInt(KEY_LAST_CALENDAR_COUNT, 0)
        )
    }

    fun save(context: Context, settings: BandLiveTilesSettings) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().apply {
            putBoolean(KEY_WEATHER_ENABLED, settings.weatherEnabled)
            putBoolean(KEY_WEATHER_USE_GPS, settings.weatherUseGps)
            putString(KEY_WEATHER_LOCATION, settings.weatherLocationName.trim())
            if (settings.weatherLatitude != null && settings.weatherLongitude != null) {
                putString(KEY_WEATHER_LAT, settings.weatherLatitude.toString())
                putString(KEY_WEATHER_LON, settings.weatherLongitude.toString())
            } else {
                remove(KEY_WEATHER_LAT)
                remove(KEY_WEATHER_LON)
            }
            putBoolean(KEY_CALENDAR_ENABLED, settings.calendarEnabled)
            putInt(KEY_CALENDAR_DAYS, settings.calendarLookaheadDays.coerceIn(1, 14))
            for (i in 0 until 4) {
                putString("call_reply_$i", settings.callQuickReplies.getOrElse(i) { "" }.take(160))
                putString("sms_reply_$i", settings.smsQuickReplies.getOrElse(i) { "" }.take(160))
            }
            putLong(KEY_LAST_WEATHER_SYNC, settings.lastWeatherSyncMillis)
            putString(KEY_LAST_WEATHER_SUMMARY, settings.lastWeatherSummary)
            putLong(KEY_LAST_CALENDAR_SYNC, settings.lastCalendarSyncMillis)
            putInt(KEY_LAST_CALENDAR_COUNT, settings.lastCalendarCount)
        }.apply()
    }
}

/**
 * Official Microsoft Band 2 Weather condition icon indices (WeatherIconIds in Microsoft.Health.App.Core).
 */
object BandWeatherIcon {
    const val CLEAR_DAY = 0
    const val CLEAR_NIGHT = 1
    const val CLOUDY = 2
    const val RAIN = 3
    const val LIGHTNING = 4
    const val RAIN_SNOW = 5
    const val SNOW = 6
    const val FOG = 7
    const val SMOKE = 8
    const val SQUALL = 9
}

data class BandWeatherDay(
    val dayLabel: String,
    val highTemp: Int,
    val lowTemp: Int,
    val iconId: Int,
    val caption: String
)

data class BandWeatherForecast(
    val locationName: String,
    val currentTemp: Int,
    val currentIconId: Int,
    val currentCaption: String,
    val isMetric: Boolean,
    val daily: List<BandWeatherDay>,
    val updatedAtMillis: Long = System.currentTimeMillis()
) {
    val unitSymbol: String get() = if (isMetric) "°C" else "°F"
    val summaryText: String get() = "$locationName · ${currentTemp}$unitSymbol $currentCaption"
}

data class ResolvedWeatherLocation(
    val name: String,
    val latitude: Double,
    val longitude: Double
)

object BandWeatherEngine {
    private const val TAG = "BandWeatherEngine"

    /** Official Microsoft Band Weather tile Page GUIDs from HealthAppConstants.Band.TilePageIds. */
    val WEATHER_LAST_UPDATED_PAGE_ID: UUID = UUID.fromString("76150e97-94cd-4d55-847f-ba7e9fc408e6")
    val WEATHER_PAGE_IDS: List<UUID> = listOf(
        UUID.fromString("b92dcd02-21f2-4208-970a-4bfc9861947e"), // 0: Now
        UUID.fromString("d0e2bf8a-a2e1-4617-8bba-d60d7b400c34"), // 1: Today
        UUID.fromString("c05f126f-f5fb-4d9a-88b6-e21c07b475d3"), // 2: Tomorrow
        UUID.fromString("e688378e-ac25-4264-ba53-b3fd9c67eaad"), // 3: Day +2
        UUID.fromString("d7b88c9f-5e41-4097-8520-d52c1b2a3b6d"), // 4: Day +3
        UUID.fromString("b646345d-1ea4-4872-b2df-b9a610a1b2f6"), // 5: Day +4
        UUID.fromString("7fd73cec-edbc-4c3a-b9b4-acde22951131")  // 6: Day +5
    )

    /**
     * Maps Open-Meteo WMO weather interpretation codes to Microsoft Band WeatherIconIds + concise captions.
     */
    fun mapWmoCodeToBandWeather(wmoCode: Int, isDay: Boolean = true): Pair<Int, String> = when (wmoCode) {
        0 -> (if (isDay) BandWeatherIcon.CLEAR_DAY else BandWeatherIcon.CLEAR_NIGHT) to "Clear"
        1 -> (if (isDay) BandWeatherIcon.CLEAR_DAY else BandWeatherIcon.CLEAR_NIGHT) to "Mostly Clear"
        2 -> BandWeatherIcon.CLOUDY to "Partly Cloudy"
        3 -> BandWeatherIcon.CLOUDY to "Cloudy"
        45, 48 -> BandWeatherIcon.FOG to "Fog"
        51, 53, 55 -> BandWeatherIcon.RAIN to "Drizzle"
        56, 57 -> BandWeatherIcon.RAIN_SNOW to "Freezing Rain"
        61, 63, 65 -> BandWeatherIcon.RAIN to "Rain"
        66, 67 -> BandWeatherIcon.RAIN_SNOW to "Rain & Snow"
        71, 73, 75, 77 -> BandWeatherIcon.SNOW to "Snow"
        80, 81, 82 -> BandWeatherIcon.RAIN to "Showers"
        85, 86 -> BandWeatherIcon.SNOW to "Snow Showers"
        95 -> BandWeatherIcon.LIGHTNING to "Storms"
        96, 99 -> BandWeatherIcon.LIGHTNING to "Thunderstorm"
        else -> BandWeatherIcon.CLOUDY to "Fair"
    }

    /**
     * Builds the ordered SetPages packets matching Microsoft.Health.App.Core CreateWeatherTileUpdate:
     *   1. LastUpdated page (layout 0) — pushed first so it lands at the far right of the tile
     *   2. Daily forecast pages in reverse order (day 5 down to Today, layout 1)
     *   3. Current conditions ("Now", layout 1) — pushed last so it is the first visible page on the Band
     */
    fun buildWeatherTilePackets(
        forecast: BandWeatherForecast,
        use24HourClock: Boolean,
        tileId: UUID = BuiltInTile.Weather.uuid
    ): List<ByteArray> {
        val packets = mutableListOf<ByteArray>()
        val formattedTime = formatWeatherUpdatedTime(forecast.updatedAtMillis, use24HourClock)
        val locLabel = forecast.locationName.trim().ifBlank { "Local" }.take(20)

        // 1. Last Updated page (layoutIndex = 0, elements 11, 21, 31)
        packets.add(
            BandTileInstaller.buildSetPagesPacket(
                tileId = tileId,
                pageId = WEATHER_LAST_UPDATED_PAGE_ID,
                layoutIndex = 0,
                elements = listOf(
                    BandTileInstaller.PageElement.Text(11, "Last Updated"),
                    BandTileInstaller.PageElement.Text(21, formattedTime),
                    BandTileInstaller.PageElement.Text(31, locLabel)
                )
            )
        )

        // 2. Daily forecast pages in reverse order (slots 6..1 -> Today is index 1)
        val daysToSend = forecast.daily.take(WEATHER_PAGE_IDS.size - 1)
        for (i in daysToSend.size - 1 downTo 0) {
            val day = daysToSend[i]
            val pageId = WEATHER_PAGE_IDS[i + 1]
            packets.add(
                BandTileInstaller.buildSetPagesPacket(
                    tileId = tileId,
                    pageId = pageId,
                    layoutIndex = 1,
                    elements = listOf(
                        BandTileInstaller.PageElement.Text(11, day.dayLabel.take(20)),
                        BandTileInstaller.PageElement.Icon(21, day.iconId.toShort()),
                        BandTileInstaller.PageElement.Text(22, "${day.highTemp}°"),
                        BandTileInstaller.PageElement.Text(23, "/${day.lowTemp}°")
                    )
                )
            )
        }

        // 3. Current conditions ("Now") page pushed last so it appears first on the wrist
        packets.add(
            BandTileInstaller.buildSetPagesPacket(
                tileId = tileId,
                pageId = WEATHER_PAGE_IDS[0],
                layoutIndex = 1,
                elements = listOf(
                    BandTileInstaller.PageElement.Text(11, "Now"),
                    BandTileInstaller.PageElement.Text(12, "|"),
                    BandTileInstaller.PageElement.Text(13, forecast.currentCaption.take(20)),
                    BandTileInstaller.PageElement.Icon(21, forecast.currentIconId.toShort()),
                    BandTileInstaller.PageElement.Text(22, "${forecast.currentTemp}°")
                )
            )
        )

        return packets
    }

    internal fun formatWeatherUpdatedTime(timestampMillis: Long, use24HourClock: Boolean): String {
        val date = Date(timestampMillis)
        return if (use24HourClock) {
            SimpleDateFormat("HH:mm", Locale.US).format(date)
        } else {
            val raw = SimpleDateFormat("h:mma", Locale.US).format(date)
            raw.replace("AM", "a").replace("PM", "p").replace("am", "a").replace("pm", "p")
        }
    }

    /**
     * Resolves coordinates from Android last-known location (if enabled & permitted) or Open-Meteo city geocoding.
     */
    fun resolveLocation(
        context: Context,
        settings: BandLiveTilesSettings,
        manualCityOverride: String? = null
    ): Result<ResolvedWeatherLocation> {
        val manualQuery = (manualCityOverride ?: if (!settings.weatherUseGps) settings.weatherLocationName else "").trim()
        if (manualQuery.isNotBlank()) {
            return geocodeCityOpenMeteo(manualQuery)
        }

        // Try device last-known GPS / Network location
        val deviceLoc = readLastKnownLocation(context)
        if (deviceLoc != null) {
            val cityName = reverseGeocodeCityName(context, deviceLoc.latitude, deviceLoc.longitude)
                ?: settings.weatherLocationName.takeIf { it.isNotBlank() }
                ?: "Current Location"
            return Result.success(ResolvedWeatherLocation(cityName, deviceLoc.latitude, deviceLoc.longitude))
        }

        // Fall back to cached coordinates or saved city name
        if (settings.weatherLatitude != null && settings.weatherLongitude != null) {
            val label = settings.weatherLocationName.ifBlank { "Saved Location" }
            return Result.success(ResolvedWeatherLocation(label, settings.weatherLatitude, settings.weatherLongitude))
        }
        if (settings.weatherLocationName.isNotBlank()) {
            return geocodeCityOpenMeteo(settings.weatherLocationName)
        }
        return Result.failure(IllegalStateException("Enter a city name or enable Location access to sync weather."))
    }

    fun geocodeCityOpenMeteo(cityQuery: String): Result<ResolvedWeatherLocation> {
        return try {
            val encoded = URLEncoder.encode(cityQuery.trim(), "UTF-8")
            val url = URL("https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=1&language=en&format=json")
            val body = httpGetString(url)
            val json = JSONObject(body)
            val results = json.optJSONArray("results")
            if (results == null || results.length() == 0) {
                return Result.failure(IllegalArgumentException("City \"$cityQuery\" was not found."))
            }
            val first = results.getJSONObject(0)
            val name = first.optString("name", cityQuery.trim())
            val lat = first.getDouble("latitude")
            val lon = first.getDouble("longitude")
            Result.success(ResolvedWeatherLocation(name = name, latitude = lat, longitude = lon))
        } catch (e: Exception) {
            Log.w(TAG, "Geocoding failed for '$cityQuery': ${e.message}")
            Result.failure(e)
        }
    }

    /**
     * Fetches current conditions + 6-day daily forecast from Open-Meteo (free, no API key).
     */
    fun fetchOpenMeteoForecast(
        location: ResolvedWeatherLocation,
        useMetric: Boolean
    ): Result<BandWeatherForecast> {
        return try {
            val tempUnit = if (useMetric) "celsius" else "fahrenheit"
            val urlStr = String.format(
                Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f" +
                    "&current=temperature_2m,weather_code,is_day" +
                    "&daily=weather_code,temperature_2m_max,temperature_2m_min" +
                    "&temperature_unit=%s&timezone=auto&forecast_days=6",
                location.latitude,
                location.longitude,
                tempUnit
            )
            val body = httpGetString(URL(urlStr))
            Result.success(parseOpenMeteoForecastJson(body, location.name, useMetric))
        } catch (e: Exception) {
            Log.w(TAG, "Open-Meteo fetch failed: ${e.message}")
            Result.failure(e)
        }
    }

    internal fun parseOpenMeteoForecastJson(
        rawJson: String,
        locationName: String,
        useMetric: Boolean,
        nowMillis: Long = System.currentTimeMillis()
    ): BandWeatherForecast {
        val root = JSONObject(rawJson)
        val current = root.getJSONObject("current")
        val curTemp = current.getDouble("temperature_2m").roundToInt()
        val curCode = current.optInt("weather_code", 2)
        val isDay = current.optInt("is_day", 1) != 0
        val (curIcon, curCaption) = mapWmoCodeToBandWeather(curCode, isDay)

        val dailyObj = root.getJSONObject("daily")
        val dates = dailyObj.getJSONArray("time")
        val codes = dailyObj.getJSONArray("weather_code")
        val highs = dailyObj.getJSONArray("temperature_2m_max")
        val lows = dailyObj.getJSONArray("temperature_2m_min")

        val dateParser = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val weekdayFormat = SimpleDateFormat("EEEE", Locale.getDefault())
        val days = mutableListOf<BandWeatherDay>()
        val count = minOf(dates.length(), codes.length(), highs.length(), lows.length(), 6)
        for (i in 0 until count) {
            val label = when (i) {
                0 -> "Today"
                1 -> "Tomorrow"
                else -> {
                    val parsed = runCatching { dateParser.parse(dates.getString(i)) }.getOrNull()
                    if (parsed != null) weekdayFormat.format(parsed) else "Day ${i + 1}"
                }
            }
            val (dayIcon, dayCaption) = mapWmoCodeToBandWeather(codes.optInt(i, 2), isDay = true)
            days.add(
                BandWeatherDay(
                    dayLabel = label,
                    highTemp = highs.getDouble(i).roundToInt(),
                    lowTemp = lows.getDouble(i).roundToInt(),
                    iconId = dayIcon,
                    caption = dayCaption
                )
            )
        }

        return BandWeatherForecast(
            locationName = locationName,
            currentTemp = curTemp,
            currentIconId = curIcon,
            currentCaption = curCaption,
            isMetric = useMetric,
            daily = days,
            updatedAtMillis = nowMillis
        )
    }

    private fun readLastKnownLocation(context: Context): Location? {
        val hasFine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
        return providers.mapNotNull { provider ->
            try {
                if (lm.isProviderEnabled(provider)) lm.getLastKnownLocation(provider) else null
            } catch (_: SecurityException) {
                null
            } catch (_: Exception) {
                null
            }
        }.maxByOrNull { it.time }
    }

    @Suppress("DEPRECATION")
    private fun reverseGeocodeCityName(context: Context, lat: Double, lon: Double): String? {
        return try {
            if (!Geocoder.isPresent()) return null
            val addresses = Geocoder(context, Locale.getDefault()).getFromLocation(lat, lon, 1)
            val addr = addresses?.firstOrNull() ?: return null
            addr.locality ?: addr.subAdminArea ?: addr.adminArea
        } catch (_: Exception) {
            null
        }
    }

    private fun httpGetString(url: URL): String {
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 10_000
            setRequestProperty("User-Agent", "Band2Companion/1.0")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("Weather service returned HTTP $code")
            }
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}

object BandCalendarSyncEngine {
    private const val TAG = "BandCalendarSync"
    const val MAX_BAND_CALENDAR_EVENTS = 8

    fun hasCalendarPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /**
     * Queries upcoming events from Android's [CalendarContract.Instances] for the next [lookaheadDays] days,
     * sorted chronologically and capped at [maxEvents] (Microsoft Band 2 supports up to 8 events).
     */
    fun queryUpcomingEvents(
        context: Context,
        lookaheadDays: Int = 7,
        maxEvents: Int = MAX_BAND_CALENDAR_EVENTS
    ): List<BandCalendarEvent> {
        if (!hasCalendarPermission(context)) return emptyList()
        val now = System.currentTimeMillis()
        val windowStart = now - 15 * 60_000L // include events that just started
        val windowEnd = now + lookaheadDays.coerceIn(1, 14) * 24L * 60L * 60L * 1000L

        val uriBuilder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(uriBuilder, windowStart)
        ContentUris.appendId(uriBuilder, windowEnd)

        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.SELF_ATTENDEE_STATUS,
            CalendarContract.Instances.STATUS
        )

        val events = mutableListOf<BandCalendarEvent>()
        try {
            val cursor = context.contentResolver.query(
                uriBuilder.build(),
                projection,
                null,
                null,
                "${CalendarContract.Instances.BEGIN} ASC"
            )
            cursor?.use { c ->
                while (c.moveToNext() && events.size < maxEvents) {
                    val eventId = c.getLong(0)
                    val title = c.getString(1)?.trim().orEmpty()
                    if (title.isBlank()) continue
                    val location = c.getString(2)?.trim().orEmpty()
                    val begin = c.getLong(3)
                    val end = c.getLong(4)
                    val allDay = c.getInt(5) != 0
                    val selfStatus = c.getInt(6)
                    val eventStatus = c.getInt(7)

                    // Skip explicitly declined events
                    if (selfStatus == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue

                    val durationMin = if (allDay) {
                        24 * 60
                    } else {
                        ((end - begin) / 60_000L).toInt().coerceIn(5, 24 * 60)
                    }
                    val accepted = when (selfStatus) {
                        CalendarContract.Attendees.ATTENDEE_STATUS_TENTATIVE -> BandCalendarAcceptedState.TENTATIVE
                        CalendarContract.Attendees.ATTENDEE_STATUS_INVITED,
                        CalendarContract.Attendees.ATTENDEE_STATUS_NONE -> BandCalendarAcceptedState.ACCEPTED
                        else -> BandCalendarAcceptedState.ACCEPTED
                    }
                    val reminderMinutes = if (allDay) {
                        null
                    } else {
                        queryFirstReminderMinutes(context, eventId) ?: 15
                    }
                    val canceled = eventStatus == CalendarContract.Events.STATUS_CANCELED

                    events.add(
                        BandCalendarEvent(
                            title = title,
                            location = location,
                            startTimeMillis = begin,
                            durationMinutes = durationMin,
                            notificationMinutes = reminderMinutes,
                            allDay = allDay,
                            acceptedState = accepted,
                            canceled = canceled
                        )
                    )
                }
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "READ_CALENDAR permission missing: ${e.message}")
        } catch (e: Exception) {
            Log.e(TAG, "Calendar query failed: ${e.message}", e)
        }
        return events
    }

    private fun queryFirstReminderMinutes(context: Context, eventId: Long): Int? {
        return try {
            context.contentResolver.query(
                CalendarContract.Reminders.CONTENT_URI,
                arrayOf(CalendarContract.Reminders.MINUTES),
                "${CalendarContract.Reminders.EVENT_ID} = ?",
                arrayOf(eventId.toString()),
                "${CalendarContract.Reminders.MINUTES} ASC"
            )?.use { c ->
                if (c.moveToFirst()) {
                    val mins = c.getInt(0)
                    if (mins >= 0) mins else null
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }
}
