package com.shiro.reband

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class BandGuidedWorkoutTest {

    @Test
    fun testCargoCommandIdsMatchFirmware() {
        val writeCmd = BandCommands.FitnessPlansFileWrite
        assertEquals(0x9B, writeCmd.facility.code)
        assertEquals(4, writeCmd.code)
        assertFalse(writeCmd.transferless)

        val maxCmd = BandCommands.FitnessPlanFileMaxSize
        assertEquals(0x9B, maxCmd.facility.code)
        assertEquals(5, maxCmd.code)
        assertTrue(maxCmd.transferless)
    }

    @Test
    fun testEncodeDecodeRoundTripAndHeaderStructure() {
        val plan = GuidedWorkoutPlan(
            id = "8c1e4a20-7f12-4c9a-9a01-000000000099",
            name = "Quick HIIT",
            subtitle = "Bodyweight",
            circuits = listOf(
                GuidedWorkoutCircuit(
                    name = "Circuit A",
                    rounds = 2,
                    exercises = listOf(
                        GuidedWorkoutExercise(name = "Push-ups", completionType = GuidedCompletionType.REPS, completionValue = 15),
                        GuidedWorkoutExercise(name = "Rest", completionType = GuidedCompletionType.SECONDS, completionValue = 30, isRest = true),
                        GuidedWorkoutExercise(name = "Plank", completionType = GuidedCompletionType.MANUAL, completionValue = 0)
                    )
                )
            )
        )

        val bin = BandGuidedWorkoutEncoder.encode(plan)

        // Verify header magic (0xF2C7), version (2), sectionCount (4)
        val hdr = ByteBuffer.wrap(bin, 0, BandGuidedWorkoutEncoder.HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0xF2C7, hdr.short.toInt() and 0xFFFF)
        assertEquals(2, hdr.get().toInt() and 0xFF)
        hdr.get() // flags
        hdr.int   // plan index
        hdr.int   // reserved
        assertEquals(4, hdr.int)
        assertEquals(bin.size, hdr.int)

        // Round-trip decode verifies CRC32, section tags, GUID, UTF-16LE strings, circuits & exercises
        val decoded = BandGuidedWorkoutEncoder.decode(bin)
        assertEquals(plan.id, decoded.id)
        assertEquals("Quick HIIT", decoded.name)
        assertEquals("Bodyweight", decoded.subtitle)
        // 2 rounds expanded into 2 sequential circuits
        assertEquals(2, decoded.circuits.size)
        assertEquals("Circuit A (1/2)", decoded.circuits[0].name)
        assertEquals("Circuit A (2/2)", decoded.circuits[1].name)

        val ex0 = decoded.circuits[0].exercises
        assertEquals(3, ex0.size)
        assertEquals("Push-ups", ex0[0].name)
        assertEquals(GuidedCompletionType.REPS, ex0[0].completionType)
        assertEquals(15, ex0[0].completionValue)
        assertFalse(ex0[0].isRest)

        assertEquals("Rest", ex0[1].name)
        assertEquals(GuidedCompletionType.SECONDS, ex0[1].completionType)
        assertEquals(30, ex0[1].completionValue)
        assertTrue(ex0[1].isRest)

        assertEquals("Plank", ex0[2].name)
        assertEquals(GuidedCompletionType.MANUAL, ex0[2].completionType)
        assertEquals(0, ex0[2].completionValue)
    }

    @Test
    fun testCorruptedByteFailsCrcCheck() {
        val bin = BandGuidedWorkoutEncoder.encode(GuidedWorkoutRepository.defaultStarterPlans().first())
        val tampered = bin.copyOf()
        tampered[tampered.lastIndex] = (tampered.last().toInt() xor 0xFF).toByte()
        assertThrows(IllegalArgumentException::class.java) {
            BandGuidedWorkoutEncoder.decode(tampered)
        }
    }

    @Test
    fun testAllStarterPlansEncodeAndDecodeCleanly() {
        val starters = GuidedWorkoutRepository.defaultStarterPlans()
        assertEquals(4, starters.size)

        for (plan in starters) {
            val bin = BandGuidedWorkoutEncoder.encode(plan)
            assertTrue("Plan '${plan.name}' should be compact (< 4KB), got ${bin.size}B", bin.size in 100..4096)
            val decoded = BandGuidedWorkoutEncoder.decode(bin)
            assertEquals(plan.name, decoded.name)
            assertEquals(plan.totalSteps, decoded.circuits.sumOf { it.exercises.size })
        }
    }
}
