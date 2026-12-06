/*
 * SPDX-FileCopyrightText: Arco (github.com/giannoccarol/cityman-camera) contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.lineageos.aperture.arco

import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.RggbChannelVector
import kotlin.math.roundToInt

/**
 * White balance gains and colour matrix for the merger, from what a DNG offers.
 *
 * The gains come straight from AsShotNeutral (they match the HAL's own to 0.5 %). The DNG does not
 * hold the colour matrix the HAL applies to its JPEGs (COLOR_CORRECTION_TRANSFORM, which is strong
 * and changes with the light), and DNG's ForwardMatrix gives a different, almost neutral colour. So the
 * matrix is interpolated from a table of the HAL's matrices measured on a KEY2 in 11 captures, keyed by
 * the red/blue balance of the scene. It is an approximation of the HAL's look from one phone and a few
 * kinds of light, not colour science.
 */
object ArcoColor {
    /** [R, Gr, Gb, B] gains for a neutral given as AsShotNeutral. */
    internal fun gainValues(neutral: FloatArray): FloatArray {
        val g = neutral[1]
        return floatArrayOf((g / neutral[0]).coerceIn(0.25f, 8f), 1f, 1f, (g / neutral[2]).coerceIn(0.25f, 8f))
    }

    fun gains(neutral: FloatArray): RggbChannelVector = gainValues(neutral).let { RggbChannelVector(it[0], it[1], it[2], it[3]) }

    /** Row-major 3x3 for a scene whose white balance gains are [gains] (R, Gr, Gb, B). */
    internal fun matrix(gains: FloatArray): FloatArray {
        val ratio = gains[0] / gains[3]
        val t = TABLE
        if (ratio <= t.first()[0]) return t.first().copyOfRange(1, 10)
        if (ratio >= t.last()[0]) return t.last().copyOfRange(1, 10)
        val i = t.indexOfLast { it[0] <= ratio }
        val w = (ratio - t[i][0]) / (t[i + 1][0] - t[i][0])
        return FloatArray(9) { k -> t[i][k + 1] * (1f - w) + t[i + 1][k + 1] * w }
    }

    fun transform(gains: FloatArray): ColorSpaceTransform {
        val m = matrix(gains)
        val ints = IntArray(18)
        for (i in 0 until 9) {
            ints[i * 2] = (m[i] * 1024).roundToInt()
            ints[i * 2 + 1] = 1024
        }
        return ColorSpaceTransform(ints)
    }

    /** Ratio of red to blue gain, then the matrix (camera after white balance to linear sRGB), row-major. */
    private val TABLE = arrayOf(
        floatArrayOf(0.585f, 1.484f, -0.578f, 0.094f, -0.094f, 0.836f, 0.258f, 0.000f, -1.188f, 2.188f), // tungsten
        floatArrayOf(0.917f, 1.742f, -0.992f, 0.250f, -0.078f, 1.109f, -0.031f, 0.180f, -1.398f, 2.219f),
        floatArrayOf(1.040f, 1.773f, -0.945f, 0.180f, -0.141f, 1.242f, -0.102f, 0.094f, -1.086f, 1.992f),
        floatArrayOf(1.105f, 1.742f, -0.820f, 0.078f, -0.117f, 1.270f, -0.156f, 0.074f, -0.953f, 1.883f),
        floatArrayOf(1.214f, 1.912f, -0.906f, -0.006f, -0.248f, 1.512f, -0.266f, 0.031f, -0.930f, 1.904f),
        floatArrayOf(1.238f, 1.922f, -1.039f, 0.117f, -0.188f, 1.391f, -0.195f, 0.023f, -0.938f, 1.914f),
        floatArrayOf(1.289f, 1.930f, -1.141f, 0.211f, -0.148f, 1.289f, -0.148f, 0.023f, -0.938f, 1.922f), // daylight
    )
}
