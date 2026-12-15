package com.shiro.reband

import org.junit.Assert.*
import org.junit.Test

class BandOobeTest {

    @Test
    fun cargoScreenConstantsMatchDecompiledSdk() {
        assertEquals(0, CargoScreen.SETTINGS)
        assertEquals(1, CargoScreen.HOME)
        assertEquals(2, CargoScreen.ME)
        assertEquals(20, CargoScreen.OOBE_UPDATES)
        assertEquals(21, CargoScreen.OOBE_ALMOST_THERE)
        assertEquals(22, CargoScreen.OOBE_PRES_BUTTON_TO_START)
    }

    @Test
    fun fireballUiEndConnectedOobeMatchesFacilityAndCode() {
        val cmd = BandCommands.UIEndConnectedOOBE
        assertEquals(Facility.ModuleFireballUI, cmd.facility)
        assertEquals(4, cmd.code)
        assertFalse(cmd.transferless)
        assertEquals("UI_EndConnectedOOBE", cmd.name)
    }

    @Test
    fun fireballUiSetSmsResponseBuilds323BytePayload() {
        val cmd = BandCommands.FireballUISetSmsResponse
        assertEquals(Facility.ModuleFireballUI, cmd.facility)
        assertEquals(7, cmd.code)
        assertFalse(cmd.transferless)
        assertEquals("FireballUI_SetSmsResponse", cmd.name)

        // Test Call Response 0: "Can't pick up right now!"
        val callPayload = cmd.payloadBuilder(mapOf("index" to 0, "message" to "Can't pick up right now!"))
        assertEquals(323, callPayload.size)
        assertEquals(0.toByte(), callPayload[0]) // index byte

        // Characters in UTF-16LE: 'C' = 0x43, 0x00
        assertEquals('C'.code.toByte(), callPayload[1])
        assertEquals(0.toByte(), callPayload[2])
        assertEquals('a'.code.toByte(), callPayload[3])
        assertEquals(0.toByte(), callPayload[4])

        // Null terminator after 24 chars (48 bytes): at offsets 49, 50
        assertEquals(0.toByte(), callPayload[49])
        assertEquals(0.toByte(), callPayload[50])

        // Remaining bytes zeroed
        assertEquals(0.toByte(), callPayload[321])
        assertEquals(0.toByte(), callPayload[322])

        // Test SMS Response 1 (index 5): "No!"
        val smsPayload = cmd.payloadBuilder(mapOf("index" to 5, "message" to "No!"))
        assertEquals(323, smsPayload.size)
        assertEquals(5.toByte(), smsPayload[0])
        assertEquals('N'.code.toByte(), smsPayload[1])
        assertEquals(0.toByte(), smsPayload[2])
        assertEquals('o'.code.toByte(), smsPayload[3])
        assertEquals(0.toByte(), smsPayload[4])
        assertEquals('!'.code.toByte(), smsPayload[5])
        assertEquals(0.toByte(), smsPayload[6])
        assertEquals(0.toByte(), smsPayload[7])
        assertEquals(0.toByte(), smsPayload[8])
    }

    @Test
    fun bandClassHardwarePartitioning() {
        assertEquals(BandClass.CARGO, BandClass.fromPcbId(1))
        assertEquals(BandClass.CARGO, BandClass.fromPcbId(9))
        assertEquals(BandClass.ENVOY, BandClass.fromPcbId(20))
        assertEquals(BandClass.ENVOY, BandClass.fromPcbId(22))
        assertEquals(BandClass.ENVOY, BandClass.fromPcbId(25))
        assertEquals(BandClass.UNKNOWN, BandClass.fromPcbId(null))
        assertEquals(BandClass.UNKNOWN, BandClass.fromPcbId(0))
        assertEquals(BandClass.CARGO, BandClass.fromPcbId(15))

        assertEquals(310, BandClass.CARGO.meTileWidth)
        assertEquals(102, BandClass.CARGO.meTileHeight)
        assertEquals(310, BandClass.ENVOY.meTileWidth)
        assertEquals(128, BandClass.ENVOY.meTileHeight)
    }

    @Test
    fun bandMeTileByteBudgetAndDimensions() {
        assertEquals(310, BandMeTile.BAND1_ME_TILE_WIDTH)
        assertEquals(102, BandMeTile.BAND1_ME_TILE_HEIGHT)
        assertEquals(63240, BandMeTile.BAND1_ME_TILE_BYTE_COUNT)
        assertEquals(63240, BandClass.CARGO.meTileByteCount)

        assertEquals(310, BandMeTile.BAND2_ME_TILE_WIDTH)
        assertEquals(128, BandMeTile.BAND2_ME_TILE_HEIGHT)
        assertEquals(79360, BandMeTile.BAND2_ME_TILE_BYTE_COUNT)
        assertEquals(79360, BandClass.ENVOY.meTileByteCount)

        // Band 1 write packet
        val cargoBytes = ByteArray(BandMeTile.BAND1_ME_TILE_BYTE_COUNT)
        val cargoPacketBytes = BandMeTile.buildWriteMeTilePacket(cargoBytes, imageId = 42)
        val parsedCargoPacket = CommandPacket.fromBytes(cargoPacketBytes)
        assertNotNull(parsedCargoPacket)
        assertEquals(Facility.ModuleFireballUI, parsedCargoPacket?.facility)
        assertEquals(17, parsedCargoPacket?.code)
        assertEquals(63240, parsedCargoPacket?.dataLength)

        // Band 2 write packet
        val envoyBytes = ByteArray(BandMeTile.BAND2_ME_TILE_BYTE_COUNT)
        val envoyPacketBytes = BandMeTile.buildWriteMeTilePacket(envoyBytes, imageId = 43)
        val parsedEnvoyPacket = CommandPacket.fromBytes(envoyPacketBytes)
        assertNotNull(parsedEnvoyPacket)
        assertEquals(Facility.ModuleFireballUI, parsedEnvoyPacket?.facility)
        assertEquals(17, parsedEnvoyPacket?.code)
        assertEquals(79360, parsedEnvoyPacket?.dataLength)
    }

    @Test
    fun bandCommandsAllContainsBand1OobeCommands() {
        val all = BandCommands.all()
        assertTrue("ALL should contain UIEndConnectedOOBE", all.contains(BandCommands.UIEndConnectedOOBE))
        assertTrue("ALL should contain FireballUISetSmsResponse", all.contains(BandCommands.FireballUISetSmsResponse))
        assertEquals(BandCommands.UIEndConnectedOOBE, BandCommands.byName("UI_EndConnectedOOBE"))
        assertEquals(BandCommands.FireballUISetSmsResponse, BandCommands.byName("FireballUI_SetSmsResponse"))
    }
}
