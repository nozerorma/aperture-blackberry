/*
 * SPDX-FileCopyrightText: Arco (github.com/giannoccarol/cityman-camera) contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 *
 * Lens shading gain map in plain floats: Camera2's LensShadingMap cannot be built outside the framework.
 */

package org.lineageos.aperture.arco

/**
 * Lens shading gains on a [columnCount] x [rowCount] grid, four channels per point in the order
 * R, Gr, Gb, B (the order of Camera2's LensShadingMap), row-major: [gains] has rows * cols * 4 floats.
 */
class ShadingMap(val columnCount: Int, val rowCount: Int, private val gains: FloatArray) {
    init {
        require(gains.size == columnCount * rowCount * 4) { "expected ${columnCount * rowCount * 4} gains, got ${gains.size}" }
    }

    fun getGainFactor(channel: Int, column: Int, row: Int): Float = gains[(row * columnCount + column) * 4 + channel]
}
