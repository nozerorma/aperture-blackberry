/*
 * SPDX-FileCopyrightText: Arco (github.com/giannoccarol/cityman-camera) contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.lineageos.aperture.arco

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Cheap statistics of 16-bit little-endian RAW frames, sampled on a grid (one pixel in 16 each way).
 * Used to measure brightness from the pixels themselves, because the exposure written in a DNG header is
 * not reliable.
 */
object RawStats {
    private const val STEP = 16

    private fun le(b: ByteBuffer): ByteBuffer = b.duplicate().order(ByteOrder.LITTLE_ENDIAN)

    private fun px(b: ByteBuffer, off: Int, stride: Int, x: Int, y: Int): Int = b.getShort(off + y * stride + x * 2).toInt() and 0xffff

    /** Mean level above black over the sampled pixels. */
    fun mean(buf: ByteBuffer, offset: Int, rowStride: Int, w: Int, h: Int, black: Float): Double {
        val b = le(buf)
        var sum = 0.0
        var n = 0
        for (y in 0 until h step STEP) for (x in 0 until w step STEP) {
            sum += maxOf(0f, px(b, offset, rowStride, x, y) - black)
            n++
        }
        return if (n > 0) sum / n else 0.0
    }

    /** Share of sampled pixels at or above 98 % of the range between black and white. */
    fun clippedShare(buf: ByteBuffer, offset: Int, rowStride: Int, w: Int, h: Int, black: Float, white: Float): Float {
        val b = le(buf)
        val limit = black + 0.98f * (white - black)
        var clipped = 0
        var n = 0
        for (y in 0 until h step STEP) for (x in 0 until w step STEP) {
            if (px(b, offset, rowStride, x, y) >= limit) clipped++
            n++
        }
        return if (n > 0) clipped.toFloat() / n else 0f
    }

    /**
     * How much brighter frame A is than frame B (same scene, same size), over the pixels where A is not
     * near clipping and is clearly above the noise floor. Null when too few pixels qualify.
     */
    fun ratio(
        a: ByteBuffer, aOffset: Int, aStride: Int,
        b: ByteBuffer, bOffset: Int, bStride: Int,
        w: Int, h: Int, black: Float, white: Float,
    ): Double? {
        val ba = le(a)
        val bb = le(b)
        val limit = black + 0.9f * (white - black)
        var sumA = 0.0
        var sumB = 0.0
        var n = 0
        for (y in 0 until h step STEP) for (x in 0 until w step STEP) {
            val va = px(ba, aOffset, aStride, x, y)
            if (va > limit || va - black < MIN_ABOVE_BLACK) continue
            sumA += va - black
            sumB += maxOf(0f, px(bb, bOffset, bStride, x, y) - black)
            n++
        }
        return if (n >= MIN_SAMPLES && sumB > 0.0) sumA / sumB else null
    }

    private const val MIN_ABOVE_BLACK = 6f
    private const val MIN_SAMPLES = 2000
}
