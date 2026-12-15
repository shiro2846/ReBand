package com.shiro.reband

import org.junit.Test
import java.util.UUID

class UuidTest {
    @Test
    fun testUuid() {
        val id = UUID.fromString("12bb15c4-1c72-4db5-8fef-f53b6818c50b")
        val bytes = id.uuidToBytes()
        println("Bytes: ${bytes.joinToString(",") { "%02X".format(it) }}")
        val back = bytes.bytesToUuid()
        println("Back: $back")
    }
}
