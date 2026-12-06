/*
 * SPDX-FileCopyrightText: Arco (github.com/giannoccarol/cityman-camera) contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.lineageos.aperture.arco

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Reads a DNG that CameraX wrote on a BlackBerry KEY2. The file is large, so it is not in the repository:
 * point ARCO_TEST_DNG at one (the expected values below are for dng/lsc0.dng of the port's work folder,
 * obtained independently with a Python reader).
 */
class DngReaderTest {
    private fun sample(): File? = System.getenv("ARCO_TEST_DNG")?.let(::File)?.takeIf { it.exists() }

    @Test
    fun readsGeometryColourAndShadingOfAKey2Dng() {
        val f = sample()
        assumeTrue("ARCO_TEST_DNG not set", f != null)
        val info = DngReader.read(f!!)
        assertEquals(4032, info.width)
        assertEquals(3024, info.height)
        assertArrayEquals(intArrayOf(1, 0, 3, 2), info.chanAt) // GRBG
        assertArrayEquals(floatArrayOf(64f, 64f, 64f, 64f), info.black, 1e-3f)
        assertEquals(1023f, info.white, 1e-3f)
        assertEquals(1f, info.neutral[1], 1e-3f)
        val shading = info.shading
        assertNotNull(shading)
        assertEquals(17, shading!!.columnCount)
        assertEquals(13, shading.rowCount)
        // Python reader, same file: centre / top-left corner gains per channel (R, Gr, Gb, B).
        assertEquals(1.001f, shading.getGainFactor(0, 8, 6), 0.01f)
        assertEquals(4.042f, shading.getGainFactor(0, 0, 0), 0.01f)
        assertEquals(3.446f, shading.getGainFactor(1, 0, 0), 0.01f)
        assertEquals(3.403f, shading.getGainFactor(2, 0, 0), 0.01f)
        assertEquals(3.070f, shading.getGainFactor(3, 0, 0), 0.01f)
    }
}
