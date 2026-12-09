package io.nonfinite.faceplate.ambient

import java.nio.ByteBuffer

/**
 * What the detectors and the still pictures need from a camera frame (YUV 4:2:0), whichever camera API delivered
 * it: a coarse grid of brightness values, and the frame packed the way a JPEG encoder takes it.
 */
object Luma {
    const val GRID_W = 32
    const val GRID_H = 24
    private const val STEP = 4

    /** The mean brightness of each grid cell (0-255) and of the whole frame. */
    class Grid(val cells: FloatArray, val mean: Double)

    /** Reduces the Y (brightness) plane to a [GRID_W] x [GRID_H] grid, reading every fourth pixel of every fourth row. */
    fun grid(y: ByteBuffer, rowStride: Int, pixelStride: Int, width: Int, height: Int): Grid {
        val sums = FloatArray(GRID_W * GRID_H)
        val counts = IntArray(GRID_W * GRID_H)
        var total = 0.0
        var n = 0
        var row = 0
        while (row < height) {
            val gy = row * GRID_H / height
            var col = 0
            while (col < width) {
                val v = y.get(row * rowStride + col * pixelStride).toInt() and 0xFF
                val cell = gy * GRID_W + col * GRID_W / width
                sums[cell] += v.toFloat()
                counts[cell]++
                total += v
                n++
                col += STEP
            }
            row += STEP
        }
        for (i in sums.indices) if (counts[i] > 0) sums[i] /= counts[i]
        return Grid(sums, if (n > 0) total / n else 0.0)
    }

    /** Packs the three planes of a YUV_420_888 frame into NV21 (Y, then V and U interleaved), what `YuvImage` compresses. */
    fun nv21(
        width: Int, height: Int,
        y: ByteBuffer, yRowStride: Int, yPixelStride: Int,
        u: ByteBuffer, uRowStride: Int, uPixelStride: Int,
        v: ByteBuffer, vRowStride: Int, vPixelStride: Int,
    ): ByteArray {
        val out = ByteArray(width * height * 3 / 2)
        var o = 0
        if (yPixelStride == 1) {
            // The usual layout: whole rows at a time.
            val rows = y.duplicate()
            for (row in 0 until height) {
                rows.position(row * yRowStride)
                rows.get(out, o, width)
                o += width
            }
        } else {
            for (row in 0 until height) {
                val base = row * yRowStride
                for (col in 0 until width) out[o++] = y.get(base + col * yPixelStride)
            }
        }
        for (row in 0 until height / 2) {
            val uBase = row * uRowStride
            val vBase = row * vRowStride
            for (col in 0 until width / 2) {
                out[o++] = v.get(vBase + col * vPixelStride)
                out[o++] = u.get(uBase + col * uPixelStride)
            }
        }
        return out
    }
}
