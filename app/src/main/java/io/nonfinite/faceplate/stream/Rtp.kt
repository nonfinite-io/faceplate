package io.nonfinite.faceplate.stream

import java.security.SecureRandom

/**
 * One RTP stream (the video or the audio of the camera stream): its payload type, clock, sender id and running
 * sequence number. Packets are built once and shared by every viewer. Used from one thread (its encoder's).
 */
class RtpTrack(val payloadType: Int, val clockRate: Int, random: SecureRandom = SecureRandom()) {
    val ssrc: Int = random.nextInt()
    private val timestampOffset = random.nextInt()
    private var sequence = random.nextInt(0x10000)

    /** Packets and payload bytes sent so far, for the sender reports. */
    var packetCount = 0L
        private set
    var octetCount = 0L
        private set

    /** The RTP timestamp of a moment on the media clock (microseconds); wraps around, as RTP timestamps do. */
    fun timestamp(timeUs: Long): Int = (timeUs * clockRate / 1_000_000L).toInt() + timestampOffset

    /** A packet with a 12-byte header and room for [payloadSize] bytes, which the caller fills from [HEADER_SIZE] on. */
    fun packet(timestamp: Int, marker: Boolean, payloadSize: Int): ByteArray {
        val p = ByteArray(HEADER_SIZE + payloadSize)
        p[0] = 0x80.toByte() // version 2, no padding, no extension, no contributing sources
        p[1] = ((if (marker) 0x80 else 0) or (payloadType and 0x7F)).toByte()
        p[2] = (sequence shr 8).toByte()
        p[3] = sequence.toByte()
        putInt(p, 4, timestamp)
        putInt(p, 8, ssrc)
        sequence = (sequence + 1) and 0xFFFF
        packetCount++
        octetCount += payloadSize
        return p
    }

    /**
     * An RTCP sender report: it ties this stream's RTP timestamps to the wall clock, which is how a player keeps the
     * picture and the sound together.
     */
    fun senderReport(wallClockMs: Long, timestamp: Int): ByteArray {
        val p = ByteArray(SENDER_REPORT_SIZE)
        p[0] = 0x80.toByte()
        p[1] = 200.toByte() // SR
        p[3] = 6 // length in 32-bit words, minus one
        putInt(p, 4, ssrc)
        putInt(p, 8, (wallClockMs / 1000 + NTP_EPOCH_OFFSET_SEC).toInt())
        putInt(p, 12, ((wallClockMs % 1000) * 0x1_0000_0000L / 1000).toInt())
        putInt(p, 16, timestamp)
        putInt(p, 20, packetCount.toInt())
        putInt(p, 24, octetCount.toInt())
        return p
    }

    companion object {
        const val HEADER_SIZE = 12
        const val SENDER_REPORT_SIZE = 28
        /** Seconds between 1900 (NTP) and 1970 (Unix). */
        private const val NTP_EPOCH_OFFSET_SEC = 2_208_988_800L

        fun putInt(b: ByteArray, at: Int, v: Int) {
            b[at] = (v ushr 24).toByte()
            b[at + 1] = (v ushr 16).toByte()
            b[at + 2] = (v ushr 8).toByte()
            b[at + 3] = v.toByte()
        }
    }
}

/** H.264 as the encoder delivers it (Annex B: NAL units behind 00 00 01 start codes) and as RTP carries it (RFC 6184). */
object H264 {
    const val NAL_IDR = 5
    const val NAL_SPS = 7
    const val NAL_PPS = 8
    /** Payload bytes per packet: fits an Ethernet frame with room for IP, UDP and RTP headers. */
    const val MAX_PAYLOAD = 1400
    private const val FU_A = 28

    /** Where one NAL unit sits inside a buffer. */
    class Nal(val offset: Int, val length: Int) {
        fun type(data: ByteArray): Int = data[offset].toInt() and 0x1F
    }

    /** The NAL units of an Annex B buffer, without their start codes. */
    fun split(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): List<Nal> {
        val end = offset + length
        val nals = ArrayList<Nal>(4)
        var start = -1
        var i = offset
        while (i + 2 < end) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 1) {
                if (start >= 0) addNal(nals, data, start, i)
                start = i + 3
                i += 3
            } else {
                i++
            }
        }
        if (start >= 0) addNal(nals, data, start, end)
        return nals
    }

    /** Zero bytes before a start code belong to it (the four-byte form), not to the unit in front. */
    private fun addNal(nals: MutableList<Nal>, data: ByteArray, start: Int, endExclusive: Int) {
        var end = endExclusive
        while (end > start && data[end - 1].toInt() == 0) end--
        if (end > start) nals.add(Nal(start, end - start))
    }

    /** One NAL unit as RTP packets: whole when it fits, else in FU-A fragments. [marker] goes on the last packet. */
    fun packetize(track: RtpTrack, data: ByteArray, nal: Nal, timestamp: Int, marker: Boolean, out: MutableList<ByteArray>, maxPayload: Int = MAX_PAYLOAD) {
        if (nal.length <= maxPayload) {
            val p = track.packet(timestamp, marker, nal.length)
            System.arraycopy(data, nal.offset, p, RtpTrack.HEADER_SIZE, nal.length)
            out.add(p)
            return
        }
        val header = data[nal.offset].toInt()
        val indicator = (header and 0xE0) or FU_A
        val type = header and 0x1F
        var at = nal.offset + 1
        val end = nal.offset + nal.length
        var first = true
        while (at < end) {
            val size = minOf(maxPayload - 2, end - at)
            val last = at + size == end
            val p = track.packet(timestamp, marker && last, size + 2)
            p[RtpTrack.HEADER_SIZE] = indicator.toByte()
            p[RtpTrack.HEADER_SIZE + 1] = ((if (first) 0x80 else 0) or (if (last) 0x40 else 0) or type).toByte()
            System.arraycopy(data, at, p, RtpTrack.HEADER_SIZE + 2, size)
            out.add(p)
            at += size
            first = false
        }
    }
}

/** AAC as RTP carries it (RFC 3640, the "AAC-hbr" mode every player knows): one encoded frame per packet. */
object Aac {
    private val SAMPLE_RATES = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)

    fun packet(track: RtpTrack, data: ByteArray, offset: Int, length: Int, timestamp: Int): ByteArray {
        val p = track.packet(timestamp, true, length + 4)
        val h = RtpTrack.HEADER_SIZE
        p[h] = 0
        p[h + 1] = 16 // one AU header of 16 bits follows
        p[h + 2] = (length shr 5).toByte() // 13 bits of size...
        p[h + 3] = ((length shl 3) and 0xF8).toByte() // ...and 3 bits of index (0)
        System.arraycopy(data, offset, p, h + 4, length)
        return p
    }

    /** The two-byte AudioSpecificConfig of AAC-LC, which the stream description carries; null for a rate AAC doesn't know. */
    fun config(sampleRate: Int, channels: Int): ByteArray? {
        val index = SAMPLE_RATES.indexOf(sampleRate)
        if (index < 0 || channels !in 1..2) return null
        val bits = (2 shl 11) or (index shl 7) or (channels shl 3) // object type 2 = AAC-LC
        return byteArrayOf((bits shr 8).toByte(), bits.toByte())
    }
}
