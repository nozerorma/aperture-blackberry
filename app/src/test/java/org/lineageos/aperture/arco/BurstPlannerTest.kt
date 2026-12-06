/*
 * SPDX-FileCopyrightText: Arco (github.com/giannoccarol/cityman-camera) contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.lineageos.aperture.arco

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plans for the KEY2's rear camera: ISO 100-6400 advertised, 1600 applied to RAW, no optical stabilisation. */
class BurstPlannerTest {
    private val key2 = PlanInput(
        isoMin = 100, isoMax = 1600, exposureMinNs = 10_420L, exposureMaxNs = 326_854_980L,
        autoIso = 1600, autoExposureNs = 83_328_624L, clipped = 0f, ois = false,
    )

    @Test
    fun dimHandheldSceneKeepsFramesShortAndIsoWithinWhatTheSensorApplies() {
        val p = BurstPlanner.plan(key2)
        assertTrue("ISO ${p.iso}", p.iso <= 1600)
        assertTrue("exposure ${p.exposureNs}", p.exposureNs <= BurstPlanner.NO_OIS_SHUTTER_NS)
        assertTrue(p.gain >= 1f)
    }

    @Test
    fun withOisTheSameSceneMayUseLongerFrames() {
        val without = BurstPlanner.plan(key2)
        val with = BurstPlanner.plan(key2.copy(ois = true))
        assertTrue(with.exposureNs >= without.exposureNs)
        assertTrue(with.exposureNs <= BurstPlanner.LOW_LIGHT_SHUTTER_NS)
    }

    @Test
    fun brightSceneIsUnderExposedAndGainRestoresTheAutoExposureBrightness() {
        val p = BurstPlanner.plan(key2.copy(autoIso = 100, autoExposureNs = 8_000_000L, clipped = 0.001f))
        assertEquals(100, p.iso)
        val brightness = p.iso.toDouble() * p.exposureNs * p.gain
        assertEquals(100.0 * 8_000_000L, brightness, 0.02 * brightness)
    }

    @Test
    fun manualExposureIsUsedAsIs() {
        val p = BurstPlanner.plan(key2.copy(manual = 400 to 10_000_000L))
        assertEquals(400, p.iso)
        assertEquals(10_000_000L, p.exposureNs)
        assertEquals(1f, p.gain, 1e-6f)
    }
}
