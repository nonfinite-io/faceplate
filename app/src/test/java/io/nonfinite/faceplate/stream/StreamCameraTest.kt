package io.nonfinite.faceplate.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StreamCameraTest {
    private val sizes = listOf(1600 to 1200, 1280 to 960, 1280 to 720, 800 to 600, 640 to 480, 320 to 240)

    @Test
    fun `the picture size is the largest that fits, in the same shape when there is one`() {
        assertEquals(1280 to 720, StreamCamera.pickSize(sizes, 1280, 720))
        assertEquals(1280 to 720, StreamCamera.pickSize(sizes, 1920, 1080)) // no 1080p on this camera
        assertEquals(640 to 480, StreamCamera.pickSize(sizes, 640, 480))
        assertEquals(320 to 240, StreamCamera.pickSize(sizes, 400, 300))
        // Nothing fits: the smallest there is.
        assertEquals(320 to 240, StreamCamera.pickSize(sizes, 160, 120))
        // No size of the same shape fits: the largest of another shape.
        assertEquals(640 to 480, StreamCamera.pickSize(listOf(640 to 480, 320 to 240), 1000, 562))
        assertNull(StreamCamera.pickSize(emptyList(), 640, 480))
    }

    @Test
    fun `the frame rate range tops out at the wanted rate and may go slower in the dark`() {
        val ranges = listOf(15 to 15, 7 to 15, 30 to 30, 15 to 30, 24 to 24)
        assertEquals(7 to 15, StreamCamera.pickFpsRange(ranges, 15))
        assertEquals(15 to 30, StreamCamera.pickFpsRange(ranges, 30))
        assertEquals(24 to 24, StreamCamera.pickFpsRange(ranges, 20)) // the next rate up
        assertEquals(7 to 15, StreamCamera.pickFpsRange(ranges, 5))
        assertEquals(15 to 30, StreamCamera.pickFpsRange(ranges, 60)) // nothing that fast: the fastest
        assertNull(StreamCamera.pickFpsRange(emptyList(), 15))
    }
}
