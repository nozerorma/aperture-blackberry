/*
 * SPDX-FileCopyrightText: Arco (github.com/giannoccarol/cityman-camera) contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 *
 * Reads what the multi-frame merger needs from a DNG written by CameraX/DngCreator.
 */

package org.lineageos.aperture.arco

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/** Metadata of one RAW capture, as DngCreator wrote it. */
class DngInfo(
    val width: Int,
    val height: Int,
    /** Quad channel (0 R, 1 G in even rows, 2 G in odd rows, 3 B) at raw (0,0), (1,0), (0,1), (1,1). */
    val chanAt: IntArray,
    val black: FloatArray,
    val white: Float,
    /** AsShotNeutral (R, G, B): the camera's response to the scene's white. */
    val neutral: FloatArray,
    val iso: Int,
    /** From the header. Not reliable once exposure changes between captures (see arco/README.md). */
    val exposureNs: Long,
    val shading: ShadingMap?,
    /** Where the 16-bit little-endian pixels start in the file, and the bytes per row. */
    val rawOffset: Long,
    val rowStride: Int,
)

object DngReader {
    private const val TAG_WIDTH = 256
    private const val TAG_HEIGHT = 257
    private const val TAG_STRIP_OFFSETS = 273
    private const val TAG_CFA_PATTERN = 33422
    private const val TAG_EXPOSURE_TIME = 33434
    private const val TAG_ISO = 34855
    private const val TAG_BLACK_LEVEL = 50714
    private const val TAG_WHITE_LEVEL = 50717
    private const val TAG_AS_SHOT_NEUTRAL = 50728
    private const val TAG_OPCODE_LIST_2 = 51009
    private const val OPCODE_GAIN_MAP = 9

    /** Parses [file]. Throws IllegalArgumentException when it is not a DNG this reader understands. */
    fun read(file: File): DngInfo = RandomAccessFile(file, "r").use { raf ->
        val buf = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length())
        parse(buf)
    }

    internal fun parse(buf: ByteBuffer): DngInfo {
        val order = when (buf.getShort(0).toInt() and 0xffff) {
            0x4949 -> ByteOrder.LITTLE_ENDIAN
            0x4d4d -> ByteOrder.BIG_ENDIAN
            else -> throw IllegalArgumentException("not a TIFF/DNG file")
        }
        buf.order(order)
        val entries = HashMap<Int, Entry>()
        readIfd(buf, buf.getInt(4), entries)
        // ISO is written in the Exif IFD by some writers; DngCreator keeps it in IFD0 (checked on the Key2).
        entries[34665]?.let { e -> if (!entries.containsKey(TAG_ISO)) readIfd(buf, numbers(buf, e)[0].toInt(), entries) }

        fun num(tag: Int): DoubleArray = numbers(buf, entries[tag] ?: throw IllegalArgumentException("missing tag $tag"))
        val width = num(TAG_WIDTH)[0].toInt()
        val height = num(TAG_HEIGHT)[0].toInt()
        val cfa = bytes(buf, entries[TAG_CFA_PATTERN] ?: throw IllegalArgumentException("no CFA pattern"))
        require(cfa.size == 4) { "unsupported CFA repeat of ${cfa.size} cells" }
        // Row-major 2x2 pattern: 0 R, 1 G, 2 B. Quad channels: a green in an even row is 1, in an odd row 2.
        val chanAt = IntArray(4) { i ->
            when (cfa[i].toInt()) {
                0 -> 0
                2 -> 3
                else -> if (i < 2) 1 else 2
            }
        }
        val black = num(TAG_BLACK_LEVEL).let { b -> FloatArray(4) { i -> b[if (b.size >= 4) i else 0].toFloat() } }
        val white = num(TAG_WHITE_LEVEL)[0].toFloat()
        val neutral = num(TAG_AS_SHOT_NEUTRAL).let { n -> FloatArray(3) { n[it].toFloat() } }
        val exposure = entries[TAG_EXPOSURE_TIME]?.let { numbers(buf, it)[0] } ?: 0.0
        val iso = entries[TAG_ISO]?.let { numbers(buf, it)[0].toInt() } ?: 100
        val stripOffset = num(TAG_STRIP_OFFSETS)[0].toLong()
        val shading = entries[TAG_OPCODE_LIST_2]?.let { shading(bytes(buf, it), chanAt) }
        return DngInfo(
            width, height, chanAt, black, white, neutral, iso, (exposure * 1e9).toLong(), shading,
            stripOffset, width * 2,
        )
    }

    // ---- TIFF -----------------------------------------------------------------------------

    private class Entry(val type: Int, val count: Int, val valuePos: Int)

    private val TYPE_SIZE = intArrayOf(0, 1, 1, 2, 4, 8, 1, 1, 2, 4, 8, 4, 8)

    private fun readIfd(buf: ByteBuffer, offset: Int, out: MutableMap<Int, Entry>) {
        val n = buf.getShort(offset).toInt() and 0xffff
        for (k in 0 until n) {
            val p = offset + 2 + 12 * k
            val tag = buf.getShort(p).toInt() and 0xffff
            val type = buf.getShort(p + 2).toInt() and 0xffff
            val count = buf.getInt(p + 4)
            val size = (TYPE_SIZE.getOrElse(type) { 1 }) * count
            out[tag] = Entry(type, count, if (size <= 4) p + 8 else buf.getInt(p + 8))
        }
    }

    private fun numbers(buf: ByteBuffer, e: Entry): DoubleArray = DoubleArray(e.count) { i ->
        val p = e.valuePos + i * TYPE_SIZE[e.type]
        when (e.type) {
            1, 7 -> (buf.get(p).toInt() and 0xff).toDouble()
            3 -> (buf.getShort(p).toInt() and 0xffff).toDouble()
            4 -> (buf.getInt(p).toLong() and 0xffffffffL).toDouble()
            5 -> (buf.getInt(p).toLong() and 0xffffffffL).toDouble() / (buf.getInt(p + 4).toLong() and 0xffffffffL).coerceAtLeast(1)
            6 -> buf.get(p).toDouble()
            8 -> buf.getShort(p).toDouble()
            9 -> buf.getInt(p).toDouble()
            10 -> buf.getInt(p).toDouble() / buf.getInt(p + 4).let { if (it == 0) 1 else it }
            11 -> buf.getFloat(p).toDouble()
            12 -> buf.getDouble(p)
            else -> throw IllegalArgumentException("unsupported TIFF type ${e.type}")
        }
    }

    private fun bytes(buf: ByteBuffer, e: Entry): ByteArray = ByteArray(e.count * TYPE_SIZE[e.type]).also { out ->
        for (i in out.indices) out[i] = buf.get(e.valuePos + i)
    }

    // ---- DNG opcodes (always big-endian) -------------------------------------------------

    /** Lens shading from the GainMap opcodes: one map per CFA position, same grid. */
    private fun shading(blob: ByteArray, chanAt: IntArray): ShadingMap? {
        val b = ByteBuffer.wrap(blob).order(ByteOrder.BIG_ENDIAN)
        val count = b.getInt(0)
        var p = 4
        var rows = 0
        var cols = 0
        var gains: FloatArray? = null
        for (i in 0 until count) {
            val id = b.getInt(p)
            val nBytes = b.getInt(p + 12)
            val body = p + 16
            p = body + nBytes
            if (id != OPCODE_GAIN_MAP) continue
            val top = b.getInt(body)
            val left = b.getInt(body + 4)
            // Body: top, left, bottom, right, plane, planes, rowPitch, colPitch, pointsV, pointsH, 4 doubles, mapPlanes, gains.
            val v = b.getInt(body + 32)
            val h = b.getInt(body + 36)
            val planes = b.getInt(body + 72)
            if (planes != 1 || v <= 0 || h <= 0) return null
            if (gains == null) { rows = v; cols = h; gains = FloatArray(rows * cols * 4) { 1f } }
            if (v != rows || h != cols) return null
            // Which quad channel sits at raw position (left % 2, top % 2): chanAt is ordered (0,0), (1,0), (0,1), (1,1).
            val ch = chanAt[(top and 1) * 2 + (left and 1)]
            for (r in 0 until rows) for (c in 0 until cols) {
                gains[(r * cols + c) * 4 + ch] = b.getFloat(body + 76 + 4 * (r * cols + c))
            }
        }
        return gains?.let { ShadingMap(cols, rows, it) }
    }
}
