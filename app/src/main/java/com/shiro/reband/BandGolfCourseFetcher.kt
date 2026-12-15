package com.shiro.reband

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class GolfCourseSearchResult(
    val id: String,
    val name: String,
    val city: String,
    val lat: Double,
    val lon: Double,
    val south: Double,
    val west: Double,
    val north: Double,
    val east: Double
)

/**
 * Keyless open-data golf course fetcher:
 *  - Course search via OpenStreetMap Nominatim (no API key)
 *  - Hole/tee/green front-center-back GPS geometry via Overpass API (no API key)
 *  - Best-effort scorecard enrichment (par / handicap / yardage) via OpenGolfAPI (no API key)
 */
object BandGolfCourseFetcher {
    private const val TAG = "BandGolfFetcher"
    private const val USER_AGENT = "ReBand-Android/1.0 (https://github.com/shiro-kun/ReBand)"
    private val OVERPASS_ENDPOINTS = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter",
        "https://overpass.private.coffee/api/interpreter"
    )

    suspend fun searchCourses(query: String): Result<List<GolfCourseSearchResult>> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.length < 2) return@withContext Result.success(emptyList())
        runCatching {
            val encoded = URLEncoder.encode("$trimmed golf", "UTF-8")
            val url = "https://nominatim.openstreetmap.org/search?q=$encoded&format=jsonv2&limit=12&addressdetails=1"
            val body = httpGet(url, timeoutMs = 10_000)
            val arr = JSONArray(body)
            val results = mutableListOf<GolfCourseSearchResult>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val lat = o.optString("lat").toDoubleOrNull() ?: continue
                val lon = o.optString("lon").toDoubleOrNull() ?: continue
                val bbox = o.optJSONArray("boundingbox")
                val south = bbox?.optString(0)?.toDoubleOrNull() ?: (lat - 0.01)
                val north = bbox?.optString(1)?.toDoubleOrNull() ?: (lat + 0.01)
                val west = bbox?.optString(2)?.toDoubleOrNull() ?: (lon - 0.01)
                val east = bbox?.optString(3)?.toDoubleOrNull() ?: (lon + 0.01)
                val name = o.optString("name").ifBlank {
                    o.optString("display_name").substringBefore(",")
                }.trim()
                val addr = o.optJSONObject("address")
                val cityParts = listOfNotNull(
                    addr?.optString("city")?.takeIf { it.isNotBlank() }
                        ?: addr?.optString("town")?.takeIf { it.isNotBlank() }
                        ?: addr?.optString("village")?.takeIf { it.isNotBlank() },
                    addr?.optString("state")?.takeIf { it.isNotBlank() }
                        ?: addr?.optString("country")?.takeIf { it.isNotBlank() }
                )
                results.add(
                    GolfCourseSearchResult(
                        id = "osm-${o.optString("osm_type")}-${o.optLong("osm_id")}",
                        name = name,
                        city = cityParts.joinToString(", "),
                        lat = lat,
                        lon = lon,
                        south = min(south, north) - 0.002,
                        west = min(west, east) - 0.002,
                        north = max(south, north) + 0.002,
                        east = max(west, east) + 0.002
                    )
                )
            }
            results.distinctBy { "${it.name.lowercase()}-${it.city.lowercase()}" }
        }
    }

    suspend fun fetchCourseDetails(searchResult: GolfCourseSearchResult): Result<GolfCourse> =
        withContext(Dispatchers.IO) {
            runCatching {
                // Ensure at least ~1.1 km half-span (for clubhouse nodes) and cap at ~2.5 km so OSM v0.6 map.json stays fast
                val south = min(searchResult.south, searchResult.lat - 0.010).coerceAtLeast(searchResult.lat - 0.022)
                val north = max(searchResult.north, searchResult.lat + 0.010).coerceAtMost(searchResult.lat + 0.022)
                val west = min(searchResult.west, searchResult.lon - 0.012).coerceAtLeast(searchResult.lon - 0.025)
                val east = max(searchResult.east, searchResult.lon + 0.012).coerceAtMost(searchResult.lon + 0.025)

                var rawJson: String? = null
                var lastErr: Exception? = null

                // 1. Primary: Official OpenStreetMap API v0.6 map.json (fast, keyless, reliable)
                try {
                    val mapUrl = "https://api.openstreetmap.org/api/0.6/map.json?bbox=$west,$south,$east,$north"
                    val candidate = httpGet(mapUrl, timeoutMs = 15_000)
                    if (candidate.trimStart().startsWith("{")) {
                        rawJson = candidate
                    }
                } catch (e: Exception) {
                    lastErr = e
                    Log.w(TAG, "OSM v0.6 map.json failed: ${e.message}")
                }

                // 2. Fallback: Overpass API mirrors
                if (rawJson == null) {
                    val bboxStr = "$south,$west,$north,$east"
                    val overpassQuery = """
                        [out:json][timeout:15];
                        (
                          way["golf"="hole"]($bboxStr);
                          way["golf"="green"]($bboxStr);
                          way["golf"="tee"]($bboxStr);
                          node["golf"="pin"]($bboxStr);
                        );
                        out geom;
                    """.trimIndent()
                    for (endpoint in OVERPASS_ENDPOINTS) {
                        try {
                            val candidate = httpPostForm(endpoint, "data=" + URLEncoder.encode(overpassQuery, "UTF-8"), 15_000)
                            if (!candidate.trimStart().startsWith("{")) {
                                throw IllegalStateException("Mirror returned non-JSON")
                            }
                            rawJson = candidate
                            break
                        } catch (e: Exception) {
                            lastErr = e
                            Log.w(TAG, "Overpass endpoint $endpoint failed: ${e.message}")
                        }
                    }
                }

                if (rawJson == null) {
                    throw lastErr ?: IllegalStateException("OpenStreetMap servers temporarily unavailable")
                }

                val parsedHoles = parseOverpassGolfElements(rawJson)
                val enrichedHoles = enrichFromOpenGolfApi(searchResult.name, parsedHoles)

                require(enrichedHoles.isNotEmpty()) {
                    "No mapped holes found. Try another course or create a custom course."
                }

                GolfCourse(
                    id = searchResult.id,
                    name = searchResult.name,
                    city = searchResult.city,
                    teeName = "Regular",
                    holes = enrichedHoles,
                    source = "OpenStreetMap"
                )
            }
        }

    /**
     * Pure-Kotlin geometry parser for Overpass JSON (`out geom;`).
     * Extracts `golf=hole` polylines and matches `golf=green` polygons to compute
     * exact Front, Center, and Back of each green along the hole's approach vector.
     */
    internal fun parseOverpassGolfElements(overpassJson: String): List<GolfHole> {
        val root = JSONObject(overpassJson)
        val elements = root.optJSONArray("elements") ?: return emptyList()

        // Pre-index node ID -> coordinate for OSM v0.6 map.json responses
        val nodeCoords = HashMap<Long, GolfCoordinate>()
        for (i in 0 until elements.length()) {
            val el = elements.getJSONObject(i)
            if (el.optString("type") == "node") {
                val id = el.optLong("id", 0L)
                val lat = el.optDouble("lat", Double.NaN)
                val lon = el.optDouble("lon", Double.NaN)
                if (id != 0L && !lat.isNaN() && !lon.isNaN()) {
                    nodeCoords[id] = GolfCoordinate(lat, lon)
                }
            }
        }

        data class RawHoleWay(
            val ref: Int,
            val par: Int,
            val handicap: Int,
            val tee: GolfCoordinate,
            val greenTarget: GolfCoordinate
        )

        val holeWays = mutableListOf<RawHoleWay>()
        val greenPolygons = mutableListOf<List<GolfCoordinate>>()
        val pinNodes = mutableListOf<GolfCoordinate>()

        for (i in 0 until elements.length()) {
            val el = elements.getJSONObject(i)
            val tags = el.optJSONObject("tags") ?: continue
            val golfTag = tags.optString("golf")
            when (golfTag) {
                "pin" -> {
                    val lat = el.optDouble("lat", Double.NaN)
                    val lon = el.optDouble("lon", Double.NaN)
                    if (!lat.isNaN() && !lon.isNaN()) {
                        pinNodes.add(GolfCoordinate(lat, lon))
                    }
                }
                "green" -> {
                    val geom = extractGeometryPoints(el, nodeCoords)
                    if (geom.size >= 3) greenPolygons.add(geom)
                }
                "hole" -> {
                    val geom = extractGeometryPoints(el, nodeCoords)
                    if (geom.size >= 2) {
                        val ref = tags.optString("ref").filter { it.isDigit() }.toIntOrNull()
                            ?: (holeWays.size + 1)
                        val par = tags.optString("par").filter { it.isDigit() }.toIntOrNull() ?: 4
                        val hcpStr = tags.optString("handicap").ifBlank { tags.optString("handicap:men") }
                        val hcp = hcpStr.filter { it.isDigit() }.toIntOrNull() ?: ref
                        holeWays.add(
                            RawHoleWay(
                                ref = ref.coerceIn(1, 18),
                                par = par.coerceIn(3, 6),
                                handicap = hcp.coerceIn(1, 18),
                                tee = geom.first(),
                                greenTarget = geom.last()
                            )
                        )
                    }
                }
            }
        }

        if (holeWays.isEmpty()) return emptyList()

        // Deduplicate by hole number and sort 1..18
        val uniqueHoles = holeWays
            .groupBy { it.ref }
            .values
            .map { it.first() }
            .sortedBy { it.ref }
            .take(18)

        return uniqueHoles.map { hw ->
            val nearestGreen = greenPolygons
                .map { poly -> poly to polygonCentroid(poly) }
                .minByOrNull { (_, centroid) -> centroid.distanceMetersTo(hw.greenTarget) }
                ?.takeIf { (_, centroid) -> centroid.distanceMetersTo(hw.greenTarget) <= 75.0 }

            val (gFront, gCenter, gBack) = if (nearestGreen != null) {
                computeFrontCenterBack(hw.tee, nearestGreen.first, nearestGreen.second)
            } else {
                val nearestPin = pinNodes.minByOrNull { it.distanceMetersTo(hw.greenTarget) }
                    ?.takeIf { it.distanceMetersTo(hw.greenTarget) <= 45.0 }
                    ?: hw.greenTarget
                Triple(nearestPin, nearestPin, nearestPin)
            }

            GolfHole(
                number = hw.ref,
                name = "Hole ${hw.ref}",
                par = hw.par,
                handicap = hw.handicap,
                lengthYards = hw.tee.distanceYardsTo(gCenter),
                tee = hw.tee,
                greenFront = gFront,
                greenCenter = gCenter,
                greenBack = gBack
            )
        }
    }

    internal fun computeFrontCenterBack(
        tee: GolfCoordinate,
        greenPoly: List<GolfCoordinate>,
        centroid: GolfCoordinate
    ): Triple<GolfCoordinate, GolfCoordinate, GolfCoordinate> {
        if (greenPoly.isEmpty()) return Triple(centroid, centroid, centroid)
        // Project polygon points onto unit vector from tee -> green centroid in local meters
        val cosLat = cos(Math.toRadians(centroid.lat))
        val dx = (centroid.lon - tee.lon) * cosLat
        val dy = centroid.lat - tee.lat
        val norm = sqrt(dx * dx + dy * dy)
        if (norm < 1e-9) return Triple(centroid, centroid, centroid)
        val ux = dx / norm
        val uy = dy / norm

        var frontPt = centroid
        var backPt = centroid
        var minProj = Double.POSITIVE_INFINITY
        var maxProj = Double.NEGATIVE_INFINITY
        for (pt in greenPoly) {
            val px = (pt.lon - centroid.lon) * cosLat
            val py = pt.lat - centroid.lat
            val proj = px * ux + py * uy
            if (proj < minProj) {
                minProj = proj
                frontPt = pt
            }
            if (proj > maxProj) {
                maxProj = proj
                backPt = pt
            }
        }
        return Triple(frontPt, centroid, backPt)
    }

    private fun polygonCentroid(points: List<GolfCoordinate>): GolfCoordinate {
        val avgLat = points.map { it.lat }.average()
        val avgLon = points.map { it.lon }.average()
        return GolfCoordinate(avgLat, avgLon)
    }

    private fun extractGeometryPoints(
        el: JSONObject,
        nodeCoords: Map<Long, GolfCoordinate>
    ): List<GolfCoordinate> {
        val geom = el.optJSONArray("geometry")
        if (geom != null && geom.length() > 0) {
            val list = ArrayList<GolfCoordinate>(geom.length())
            for (j in 0 until geom.length()) {
                val pt = geom.getJSONObject(j)
                val lat = pt.optDouble("lat", Double.NaN)
                val lon = pt.optDouble("lon", Double.NaN)
                if (!lat.isNaN() && !lon.isNaN()) {
                    list.add(GolfCoordinate(lat, lon))
                }
            }
            return list
        }
        val nodes = el.optJSONArray("nodes") ?: return emptyList()
        val list = ArrayList<GolfCoordinate>(nodes.length())
        for (j in 0 until nodes.length()) {
            val coord = nodeCoords[nodes.optLong(j, 0L)]
            if (coord != null) list.add(coord)
        }
        return list
    }

    /**
     * Best-effort scorecard enrichment via keyless OpenGolfAPI (`api.opengolfapi.org`).
     * Fills in official par / stroke index / yardage if available; never fails the main OSM fetch.
     */
    private fun enrichFromOpenGolfApi(courseName: String, holes: List<GolfHole>): List<GolfHole> {
        if (holes.isEmpty()) return holes
        return runCatching {
            val q = URLEncoder.encode(courseName.take(40), "UTF-8")
            val searchBody = httpGet("https://api.opengolfapi.org/v1/courses/search?q=$q", timeoutMs = 5_000)
            val root = JSONObject(searchBody)
            val courses = root.optJSONArray("courses") ?: root.optJSONArray("data") ?: return holes
            if (courses.length() == 0) return holes
            val courseId = courses.getJSONObject(0).optString("id").ifBlank { return holes }
            val detailBody = httpGet("https://api.opengolfapi.org/v1/courses/$courseId", timeoutMs = 5_000)
            val detail = JSONObject(detailBody)
            val holesArr = detail.optJSONArray("holes")
                ?: detail.optJSONObject("scorecard")?.optJSONArray("holes")
                ?: return holes

            val metaByNum = mutableMapOf<Int, Triple<Int, Int, Int>>()
            for (i in 0 until holesArr.length()) {
                val ho = holesArr.getJSONObject(i)
                val num = ho.optInt("number", ho.optInt("hole", i + 1))
                val par = ho.optInt("par", 0)
                val hcp = ho.optInt("handicap", ho.optInt("stroke_index", 0))
                val yds = ho.optInt("yardage", ho.optInt("yards", 0))
                metaByNum[num] = Triple(par, hcp, yds)
            }
            holes.map { h ->
                val meta = metaByNum[h.number] ?: return@map h
                h.copy(
                    par = if (meta.first in 3..6) meta.first else h.par,
                    handicap = if (meta.second in 1..18) meta.second else h.handicap,
                    lengthYards = if (h.lengthYards <= 0 && meta.third > 0) meta.third else h.lengthYards
                )
            }
        }.getOrDefault(holes)
    }

    private fun httpGet(urlStr: String, timeoutMs: Int): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = BufferedReader(InputStreamReader(stream)).use { it.readText() }
            if (code !in 200..299) throw IllegalStateException("HTTP $code from $urlStr")
            return body
        } finally {
            conn.disconnect()
        }
    }

    private fun httpPostForm(urlStr: String, formBody: String, timeoutMs: Int): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            setRequestProperty("Accept", "application/json")
        }
        try {
            conn.outputStream.use { it.write(formBody.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = BufferedReader(InputStreamReader(stream)).use { it.readText() }
            if (code !in 200..299) throw IllegalStateException("HTTP $code from $urlStr")
            return body
        } finally {
            conn.disconnect()
        }
    }
}
