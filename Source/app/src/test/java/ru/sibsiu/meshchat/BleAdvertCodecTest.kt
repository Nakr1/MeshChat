package ru.sibsiu.meshchat

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.sibsiu.meshchat.transport.BleAdvertCodec

class BleAdvertCodecTest {

    private val tagA = BleAdvertCodec.tagOf("AAAAnodeIdAAAAAAAAAAAA")
    private val tagB = BleAdvertCodec.tagOf("BBBBnodeIdBBBBBBBBBBBB")
    private val psm = 0x0081

    @Test
    fun advertFitsLegacyAdvertisingBudget() {
        val payload = BleAdvertCodec.encode(BleAdvertCodec.VERSION, tagA, psm)

        val adStructure = 1 + 1 + 16 + payload.size
        assertTrue("реклама не должна превышать 31 байт: $adStructure", adStructure <= 31)
        assertEquals(BleAdvertCodec.SIZE, payload.size)
        assertEquals(7, payload.size)
    }

    @Test
    fun advertRoundTripKeepsTagAndPsm() {
        val payload = BleAdvertCodec.encode(BleAdvertCodec.VERSION, tagA, psm)
        val decoded = BleAdvertCodec.decode(payload)
        assertEquals(BleAdvertCodec.VERSION, decoded?.version)
        assertArrayEquals(tagA, decoded?.tag)
        assertEquals(psm, decoded?.psm)
    }

    @Test
    fun psmIsEncodedBigEndianInBothBytes() {
        val payload = BleAdvertCodec.encode(BleAdvertCodec.VERSION, tagA, 0x1234)
        assertEquals(0x12.toByte(), payload[5])
        assertEquals(0x34.toByte(), payload[6])
        assertEquals(0x1234, BleAdvertCodec.decode(payload)?.psm)
        assertEquals(0xFFFF, BleAdvertCodec.decode(
            BleAdvertCodec.encode(BleAdvertCodec.VERSION, tagA, 0xFFFF)
        )?.psm)
    }

    @Test
    fun foreignAdvertsAreRejected() {
        assertNull("чужая версия формата", BleAdvertCodec.decode(byteArrayOf(9, 1, 2, 3, 4, 5, 6)))
        assertNull("слишком короткие данные", BleAdvertCodec.decode(byteArrayOf(1, 2)))
        assertNull("пустые данные", BleAdvertCodec.decode(null))
    }

    @Test
    fun tagIsDerivedFromNodeIdAndStable() {
        val nodeId = "i5RFzuyn2qH0JbsYjvfpSA"
        assertArrayEquals(BleAdvertCodec.tagOf(nodeId), BleAdvertCodec.tagOf(nodeId))
        assertEquals(BleAdvertCodec.TAG_SIZE, BleAdvertCodec.tagOf(nodeId).size)
        assertTrue(
            "разные узлы должны давать разные метки",
            BleAdvertCodec.compareTags(BleAdvertCodec.tagOf(nodeId), BleAdvertCodec.tagOf("other")) != 0,
        )
    }

    @Test
    fun initiatorIsDeterministicForBothSides() {
        val ab = BleAdvertCodec.compareTags(tagA, tagB)
        val ba = BleAdvertCodec.compareTags(tagB, tagA)

        assertEquals(-ab, ba)
        assertTrue("сравнение не должно быть нулевым", ab != 0)
    }

    @Test
    fun hexRenderingIsShortAndStable() {
        val hex = BleAdvertCodec.toHex(tagA)
        assertEquals(8, hex.length)
        assertEquals(hex, BleAdvertCodec.toHex(tagA))
        assertEquals("0x0081", BleAdvertCodec.psmHex(psm))
    }
}
