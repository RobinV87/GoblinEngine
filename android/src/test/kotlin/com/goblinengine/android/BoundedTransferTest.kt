package com.goblinengine.android

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException

class BoundedTransferTest {
    @Test fun exactLimitAndHash() {
        val bytes = "abc".toByteArray()
        val output = ByteArrayOutputStream()
        val result = BoundedTransfer.copy(ByteArrayInputStream(bytes), output, 3)
        assertArrayEquals(bytes, output.toByteArray())
        assertEquals(3L, result.bytes)
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", result.sha256)
    }
    @Test fun rejectsOversize() {
        val output = ByteArrayOutputStream()
        assertThrows(IOException::class.java) {
            BoundedTransfer.copy(ByteArrayInputStream(ByteArray(100)), output, 99)
        }
        assertEquals(0, output.size())
    }
    @Test fun propagatesWriteFailure() {
        val output = object : java.io.OutputStream() {
            override fun write(b: Int) { throw IOException("Injected write failure") }
        }
        assertThrows(IOException::class.java) {
            BoundedTransfer.copy(ByteArrayInputStream(byteArrayOf(1)), output, 1)
        }
    }
}
