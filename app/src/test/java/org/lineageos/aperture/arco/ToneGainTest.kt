/*
 * SPDX-FileCopyrightText: Arco (github.com/giannoccarol/cityman-camera) contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.lineageos.aperture.arco

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToneGainTest {
    @Test
    fun underExposureRuleMatchesTheFittedPoints() {
        assertEquals(1.5f, MultiFrameProcessor.toneGain(0.7f), 1e-4f)
        assertEquals(2.73f, MultiFrameProcessor.toneGain(1.1f), 0.02f)
        assertEquals(0.96f, MultiFrameProcessor.toneGain(0.4f), 0.02f)
    }

    @Test
    fun brightnessMultiplierPullsDarkScenesUpAndBrightOnesDown() {
        assertEquals(1f, MultiFrameProcessor.brightnessMultiplier(0.088f), 1e-4f)
        assertTrue(MultiFrameProcessor.brightnessMultiplier(0.066f) > 1.2f)  // dark room
        assertTrue(MultiFrameProcessor.brightnessMultiplier(0.133f) < 1f)    // bright sky
    }

    @Test
    fun brightnessMultiplierIsBoundedAndNeutralWhenUnknown() {
        assertEquals(1f, MultiFrameProcessor.brightnessMultiplier(0f), 0f)
        assertEquals(1.7f, MultiFrameProcessor.brightnessMultiplier(0.01f), 1e-4f)
        assertEquals(0.85f, MultiFrameProcessor.brightnessMultiplier(0.5f), 1e-4f)
    }
}
