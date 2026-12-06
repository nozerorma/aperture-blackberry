/*
 * SPDX-FileCopyrightText: Arco (github.com/giannoccarol/cityman-camera) contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.lineageos.aperture.arco

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RawStatsTest {
    // Big enough for the 2000-sample minimum on the 1-in-16 grid (real frames are 4032 x 3024).
    private val w = 2016
    private val h = 1512

    private fun frame(f: (x: Int, y: Int) -> Int): ByteBuffer {
        val b = ByteBuffer.allocate(w * h * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (y in 0 until h) for (x in 0 until w) b.putShort((y * w + x) * 2, f(x, y).toShort())
        return b
    }

    @Test
    fun ratioIsTheExposureRatioEvenWhereTheBrightFrameClips() {
        // Scene: a ramp 80..900 above black 64; the metering frame is twice as bright and clips at 1023.
        val scene = { x: Int, _: Int -> 64 + 20 + x * 800 / w }
        val dark = frame { x, y -> scene(x, y) }
        val bright = frame { x, y -> minOf(1023, 64 + 2 * (scene(x, y) - 64)) }
        val r = RawStats.ratio(bright, 0, w * 2, dark, 0, w * 2, w, h, 64f, 1023f)
        assertNotNull(r)
        assertEquals(2.0, r!!, 0.01)
    }

    @Test
    fun ratioIsNullWhenNothingQualifies() {
        val black = frame { _, _ -> 64 }
        assertNull(RawStats.ratio(black, 0, w * 2, black, 0, w * 2, w, h, 64f, 1023f))
    }

    @Test
    fun meanAndClippedShare() {
        val half = frame { x, _ -> if (x < w / 2) 1023 else 64 + 100 }
        assertEquals(0.5f, RawStats.clippedShare(half, 0, w * 2, w, h, 64f, 1023f), 0.02f)
        assertEquals((959 + 100) / 2.0, RawStats.mean(half, 0, w * 2, w, h, 64f), 5.0)
    }
}
