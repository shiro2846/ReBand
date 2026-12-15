package com.shiro.reband

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class BandGolfCourseTest {

    @Test
    fun encodeDecodeGolfCourseRoundTrip() {
        val hole1 = GolfHole(
            number = 1,
            name = "Hole 1",
            par = 4,
            handicap = 7,
            lengthYards = 381,
            tee = GolfCoordinate(36.5683, -121.9506),
            greenFront = GolfCoordinate(36.5712, -121.9506),
            greenCenter = GolfCoordinate(36.5714, -121.9506),
            greenBack = GolfCoordinate(36.5716, -121.9506)
        )
        val hole2 = GolfHole(
            number = 2,
            name = "Hole 2",
            par = 5,
            handicap = 3,
            lengthYards = 502,
            tee = GolfCoordinate(36.5720, -121.9502),
            greenFront = GolfCoordinate(36.5760, -121.9502),
            greenCenter = GolfCoordinate(36.5762, -121.9502),
            greenBack = GolfCoordinate(36.5764, -121.9502)
        )
        val course = GolfCourse(
            id = "test-pebble-1",
            name = "Pebble Beach Golf Links",
            city = "Pebble Beach, CA",
            teeName = "Blue",
            holes = listOf(hole1, hole2)
        )

        val raw = BandGolfCourseCodec.encode(course, useMeters = false)
        // Verify header magic (0x676F), version (1), dirCount (3)
        val hdr = ByteBuffer.wrap(raw, 0, 24).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(BandGolfCourseCodec.MAGIC, hdr.short)
        assertEquals(BandGolfCourseCodec.VERSION, hdr.get())
        assertEquals(0.toByte(), hdr.get()) // yards flag
        hdr.position(0x0C)
        assertEquals(3, hdr.int)

        val decoded = BandGolfCourseCodec.decode(raw)
        assertEquals("Pebble Beach Golf Links", decoded.name)
        assertEquals("Pebble Beach, CA", decoded.city)
        assertEquals("Blue", decoded.teeName)
        assertEquals(2, decoded.holes.size)
        assertEquals(4, decoded.holes[0].par)
        assertEquals(7, decoded.holes[0].handicap)
        assertEquals(381, decoded.holes[0].lengthYards)
        assertEquals(36.5683, decoded.holes[0].tee.lat, 1e-6)
        assertEquals(-121.9506, decoded.holes[0].tee.lon, 1e-6)
        assertEquals(36.5712, decoded.holes[0].greenFront.lat, 1e-6)
        assertEquals(36.5714, decoded.holes[0].greenCenter.lat, 1e-6)
        assertEquals(36.5716, decoded.holes[0].greenBack.lat, 1e-6)
        assertEquals(5, decoded.holes[1].par)
    }

    @Test
    fun computeFrontCenterBackProjectsAlongApproachVector() {
        // Tee is directly south of green; green extends from lat 37.0030 (front) to 37.0034 (back)
        val tee = GolfCoordinate(37.0000, -122.0000)
        val poly = listOf(
            GolfCoordinate(37.0030, -122.0000), // front (closest to tee)
            GolfCoordinate(37.0032, -122.0002), // left
            GolfCoordinate(37.0034, -122.0000), // back (farthest from tee)
            GolfCoordinate(37.0032, -121.9998)  // right
        )
        val center = GolfCoordinate(37.0032, -122.0000)
        val (front, mid, back) = BandGolfCourseFetcher.computeFrontCenterBack(tee, poly, center)

        assertEquals(37.0030, front.lat, 1e-6)
        assertEquals(37.0032, mid.lat, 1e-6)
        assertEquals(37.0034, back.lat, 1e-6)
    }

    @Test
    fun haversineDistanceYardsReasonable() {
        val tee = GolfCoordinate(36.5683, -121.9506)
        val green = GolfCoordinate(36.5714, -121.9506)
        val yards = tee.distanceYardsTo(green)
        // ~0.0031 deg latitude ≈ 344 m ≈ 376 yds
        assertTrue("Expected ~376 yds, got $yards", yards in 360..395)
    }

    @Test fun golfHasItsOwnDestination() {
        assertEquals(3, fitnessTabFor(3, BandClass.ENVOY))
        assertEquals(2, fitnessTabFor(2, BandClass.ENVOY))
        assertEquals(0, fitnessTabFor(3, BandClass.CARGO))
        assertEquals(1, fitnessTabFor(1, BandClass.CARGO))
    }

    @Test fun previouslyFabricatedCourseCannotSync() {
        val holes = (1..18).map { GolfHole(it, greenCenter = GolfCoordinate(42.0, -88.0)) }
        assertEquals(true, GolfCourse(name = "Missing", holes = holes, source = "OpenStreetMap").hasPlaceholderGreens)
    }
}
