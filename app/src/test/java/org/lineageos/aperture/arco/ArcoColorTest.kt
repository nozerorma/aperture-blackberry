/*
 * SPDX-FileCopyrightText: Arco (github.com/giannoccarol/cityman-camera) contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.lineageos.aperture.arco

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class ArcoColorTest {
    @Test
    fun gainsComeFromTheNeutral() {
        // AsShotNeutral of a KEY2 DNG: the HAL's gains in that scene were 1.996 / 1 / 1.633.
        val g = ArcoColor.gainValues(floatArrayOf(0.5f, 1f, 0.609f))
        assertArrayEquals(floatArrayOf(2.0f, 1f, 1f, 1.642f), g, 0.005f)
    }

    @Test
    fun matrixAtATablePointIsTheMeasuredOne() {
        // 4 captures with gains about (1.95, 1.65): the HAL matrix was [1.91 -0.91 0; -0.25 1.51 -0.27; 0.03 -0.93 1.9]
        val m = ArcoColor.matrix(floatArrayOf(1.214f, 1f, 1f, 1f))
        assertEquals(1.912f, m[0], 1e-3f)
        assertEquals(-0.906f, m[1], 1e-3f)
        assertEquals(1.512f, m[4], 1e-3f)
        assertEquals(1.904f, m[8], 1e-3f)
    }

    @Test
    fun matrixRowsKeepWhiteAsWhite() {
        // A neutral stays neutral if every row sums to 1 (the HAL's do, within 1 %).
        for (r in floatArrayOf(0.4f, 0.585f, 0.75f, 1.0f, 1.16f, 1.226f, 1.26f, 1.289f, 1.6f)) {
            val m = ArcoColor.matrix(floatArrayOf(r, 1f, 1f, 1f))
            for (row in 0 until 3) assertEquals("ratio $r row $row", 1f, m[row * 3] + m[row * 3 + 1] + m[row * 3 + 2], 0.03f)
        }
    }

    @Test
    fun matrixInterpolatesAndClamps() {
        val lo = ArcoColor.matrix(floatArrayOf(0.1f, 1f, 1f, 1f))
        val first = ArcoColor.matrix(floatArrayOf(0.585f, 1f, 1f, 1f))
        assertArrayEquals(first, lo, 1e-6f)
        val mid = ArcoColor.matrix(floatArrayOf(1.0f, 1f, 1f, 1f))
        val a = ArcoColor.matrix(floatArrayOf(0.917f, 1f, 1f, 1f))
        val b = ArcoColor.matrix(floatArrayOf(1.040f, 1f, 1f, 1f))
        for (k in 0 until 9) assertEquals(true, mid[k] >= minOf(a[k], b[k]) - 1e-4f && mid[k] <= maxOf(a[k], b[k]) + 1e-4f)
    }
}
