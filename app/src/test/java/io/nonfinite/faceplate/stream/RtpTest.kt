package io.nonfinite.faceplate.stream

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RtpTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test
    fun `annex b is split at three and four byte start codes`() {
        val data = bytes(0, 0, 0, 1, 0x67, 1, 2, 0, 0, 1, 0x68, 3, 0, 0, 0, 1, 0x65, 9, 9, 9)
        val nals = H264.split(data)
        assertEquals(listOf(H264.NAL_SPS, H264.NAL_PPS, H264.NAL_IDR), nals.map { it.type(data) })
        assertEquals(listOf(3, 2, 4), nals.map { it.length })
        assertTrue(H264.split(bytes(1, 2, 3)).isEmpty())
    }

    @Test
    fun `a small unit travels whole and the marker ends the picture`() {
        val track = RtpTrack(96, 90_000)
        val data = bytes(0x65, 1, 2, 3)
        val out = ArrayList<ByteArray>()
        H264.packetize(track, data, H264.Nal(0, data.size), 1234, true, out)
        val p = out.single()
        assertEquals(0x80, p[0].toInt() and 0xFF)
        assertEquals(0x80 or 96, p[1].toInt() and 0xFF)
        assertArrayEquals(data, p.copyOfRange(RtpTrack.HEADER_SIZE, p.size))
        assertEquals(1L, track.packetCount)
        assertEquals(4L, track.octetCount)
    }

    @Test
    fun `a large unit is cut into fragments that put it back together`() {
        val track = RtpTrack(96, 90_000)
        val nal = ByteArray(3000) { (it % 251).toByte() }
        nal[0] = 0x65 // nal_ref_idc 3, type 5
        val out = ArrayList<ByteArray>()
        H264.packetize(track, nal, H264.Nal(0, nal.size), 99, true, out, maxPayload = 1000)
        assertEquals(4, out.size)
        val h = RtpTrack.HEADER_SIZE
        val rebuilt = ArrayList<Byte>()
        out.forEachIndexed { i, p ->
            assertTrue(p.size - h <= 1000)
            assertEquals(0x60 or 28, p[h].toInt() and 0xFF) // FU-A, same importance as the unit
            val fu = p[h + 1].toInt() and 0xFF
            assertEquals(5, fu and 0x1F)
            assertEquals(i == 0, fu and 0x80 != 0)
            assertEquals(i == out.lastIndex, fu and 0x40 != 0)
            assertEquals(i == out.lastIndex, p[1].toInt() and 0x80 != 0) // marker only on the last one
            rebuilt.addAll(p.copyOfRange(h + 2, p.size).toList())
        }
        assertArrayEquals(nal.copyOfRange(1, nal.size), rebuilt.toByteArray())
        // Sequence numbers count up by one.
        val seq = out.map { ((it[2].toInt() and 0xFF) shl 8) or (it[3].toInt() and 0xFF) }
        for (i in 1 until seq.size) assertEquals((seq[i - 1] + 1) and 0xFFFF, seq[i])
    }

    @Test
    fun `timestamps follow the clock rate`() {
        val track = RtpTrack(96, 90_000)
        assertEquals(90_000, track.timestamp(2_000_000) - track.timestamp(1_000_000))
        val audio = RtpTrack(97, 16_000)
        assertEquals(1024, audio.timestamp(64_000) - audio.timestamp(0))
    }

    @Test
    fun `an aac frame gets its size header`() {
        val track = RtpTrack(97, 16_000)
        val frame = ByteArray(300) { it.toByte() }
        val p = Aac.packet(track, frame, 0, frame.size, 5)
        val h = RtpTrack.HEADER_SIZE
        assertEquals(0x80 or 97, p[1].toInt() and 0xFF)
        assertEquals(16, ((p[h].toInt() and 0xFF) shl 8) or (p[h + 1].toInt() and 0xFF))
        assertEquals(300, (((p[h + 2].toInt() and 0xFF) shl 8) or (p[h + 3].toInt() and 0xFF)) shr 3)
        assertArrayEquals(frame, p.copyOfRange(h + 4, p.size))
    }

    @Test
    fun `the aac description names the rate and the channels`() {
        assertArrayEquals(bytes(0x14, 0x08), Aac.config(16_000, 1))
        assertArrayEquals(bytes(0x12, 0x10), Aac.config(44_100, 2))
        assertNull(Aac.config(12_345, 1))
    }

    @Test
    fun `a sender report ties the timestamp to the wall clock`() {
        val track = RtpTrack(96, 90_000)
        track.packet(0, false, 100)
        val r = track.senderReport(1_000_500L, 777)
        assertEquals(RtpTrack.SENDER_REPORT_SIZE, r.size)
        assertEquals(200, r[1].toInt() and 0xFF)
        fun int(at: Int) = ((r[at].toInt() and 0xFF) shl 24) or ((r[at + 1].toInt() and 0xFF) shl 16) or ((r[at + 2].toInt() and 0xFF) shl 8) or (r[at + 3].toInt() and 0xFF)
        assertEquals(track.ssrc, int(4))
        assertEquals((1000L + 2_208_988_800L).toInt(), int(8))
        assertEquals(Int.MIN_VALUE, int(12)) // half a second
        assertEquals(777, int(16))
        assertEquals(1, int(20))
        assertEquals(100, int(24))
    }
}
