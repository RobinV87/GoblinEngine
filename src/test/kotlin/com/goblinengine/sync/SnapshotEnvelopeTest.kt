package com.goblinengine.sync

import org.junit.Assert.*
import org.junit.Test
import javax.crypto.AEADBadTagException

class SnapshotEnvelopeTest {
    private val key = ByteArray(32) { it.toByte() }
    private val plaintext = "GoblinSync interoperability".toByteArray()

    @Test fun crossLanguageVector() {
        val hex = "47533031000102030405060708090a0b006db477ac8b9162e322b7e2df9d1d1feca6e2469119361051139cd4ff50c9afad0e067c8acf48ffd50816"
        val bytes = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        assertArrayEquals(plaintext, SnapshotEnvelope.decrypt("bookgoblin", 7, key, bytes))
    }

    @Test fun roundTripAndRandomNonce() {
        val encoded = SnapshotEnvelope.generateRecoveryKey()
        assertEquals(32, SnapshotEnvelope.decodeRecoveryKey(encoded).size)
        val a = SnapshotEnvelope.encrypt("reader", 0, key, plaintext)
        val b = SnapshotEnvelope.encrypt("reader", 0, key, plaintext)
        assertFalse(a.contentEquals(b))
        assertArrayEquals(plaintext, SnapshotEnvelope.decrypt("reader", 0, key, a))
    }

    @Test fun cannotMoveSnapshotBetweenAppsOrRevisions() {
        val data = SnapshotEnvelope.encrypt("reader", 2, key, plaintext)
        assertThrows(AEADBadTagException::class.java) { SnapshotEnvelope.decrypt("fit", 2, key, data) }
        assertThrows(AEADBadTagException::class.java) { SnapshotEnvelope.decrypt("reader", 1, key, data) }
        assertThrows(AEADBadTagException::class.java) { SnapshotEnvelope.decrypt("reader", 2, ByteArray(32), data) }
        data[data.lastIndex] = (data.last().toInt() xor 1).toByte()
        assertThrows(AEADBadTagException::class.java) { SnapshotEnvelope.decrypt("reader", 2, key, data) }
    }

    @Test fun rejectInvalidInputsAndInsecureEndpoint() {
        assertThrows(IllegalArgumentException::class.java) { SnapshotEnvelope.encrypt("../reader", 0, key, plaintext) }
        assertThrows(IllegalArgumentException::class.java) { SnapshotEnvelope.encrypt("reader", -1, key, plaintext) }
        assertThrows(IllegalArgumentException::class.java) { SnapshotClient("http://192.168.1.9:8765", "a".repeat(43)) }
        assertThrows(IllegalArgumentException::class.java) { SnapshotClient("https://user@host", "a".repeat(43)) }
    }
}
