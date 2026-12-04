package com.vecolam.dngcamera.data

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Fast full-resolution preview of a DNG written by this app (one uncompressed 16-bit Bayer image).
 * Follows the DNG rendering steps in a simplified form: black/white level, lens shading gain maps
 * (OpcodeList2), demosaicing (Malvar-He-Cutler), white balance, forward matrix to sRGB, tone curve,
 * default crop and orientation. Runs on all cores. Anything it does not understand returns null,
 * and the caller falls back to Android's decoder. Pure Kotlin, so it can be tested on the JVM.
 */
object DngDeveloper {

    class Result(val width: Int, val height: Int)

    /** Parsed facts needed for rendering. */
    private class Raw(
        val data: ByteArray,
        val dataOffset: Int,
        val rawWidth: Int,
        val rawHeight: Int,
        val littleEndian: Boolean,
        val cfa: IntArray,            // color (0 R, 1 G, 2 B) at (y & 1) * 2 + (x & 1)
        val black: Float,
        val white: Float,
        val cropX: Int, val cropY: Int, val cropW: Int, val cropH: Int,
        val orientation: Int,
        val cameraToSrgb: FloatArray, // 3x3, white-balanced camera RGB -> linear sRGB
        val wbGains: FloatArray,      // per color R, G, B
        val gainMaps: Array<GainMap?> // per CFA site (y & 1) * 2 + (x & 1)
    )

    private class GainMap(
        val pointsV: Int, val pointsH: Int,
        val spacingV: Double, val spacingH: Double,
        val originV: Double, val originH: Double,
        val gains: FloatArray
    ) {
        /** Gain at a relative position (0..1 over the image). */
        fun at(v: Double, h: Double): Float {
            val fv = ((v - originV) / spacingV).coerceIn(0.0, (pointsV - 1).toDouble())
            val fh = ((h - originH) / spacingH).coerceIn(0.0, (pointsH - 1).toDouble())
            val v0 = min(fv.toInt(), pointsV - 2).coerceAtLeast(0)
            val h0 = min(fh.toInt(), pointsH - 2).coerceAtLeast(0)
            val v1 = min(v0 + 1, pointsV - 1)
            val h1 = min(h0 + 1, pointsH - 1)
            val tv = (fv - v0).toFloat()
            val th = (fh - h0).toFloat()
            val a = gains[v0 * pointsH + h0]
            val b = gains[v0 * pointsH + h1]
            val c = gains[v1 * pointsH + h0]
            val d = gains[v1 * pointsH + h1]
            return (a + (b - a) * th) * (1 - tv) + (c + (d - c) * th) * tv
        }
    }

    /** Output size after crop and orientation, or null when the file can't be developed here. */
    fun outputSize(dng: ByteArray): Result? = parse(dng)?.let { size(it) }

    /**
     * Develops [dng]. [writeRow] receives each output row as ARGB pixels; it is called from several
     * threads at once, each with its own row buffer and a different row index.
     */
    fun develop(dng: ByteArray, threads: Int = Runtime.getRuntime().availableProcessors(), writeRow: (y: Int, argb: IntArray) -> Unit): Result? {
        val raw = parse(dng) ?: return null
        val out = size(raw)
        val tone = toneLut()
        // 16-bit pixels in one bulk copy: much faster to read than assembling bytes for every access
        val pixels = ShortArray(raw.rawWidth * raw.rawHeight)
        ByteBuffer.wrap(raw.data, raw.dataOffset, pixels.size * 2)
            .order(if (raw.littleEndian) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
            .asShortBuffer().get(pixels)
        val gains = GainTable.build(raw)
        val ctx = Ctx(raw, pixels, gains)
        val pool = Executors.newFixedThreadPool(max(1, threads)) { r ->
            Thread {
                // Below the camera and the UI (not available in JVM unit tests)
                try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) } catch (_: Throwable) {}
                r.run()
            }.apply { name = "DngDeveloper" }
        }
        try {
            val bands = max(1, threads) * 4
            val rowsPerBand = (out.height + bands - 1) / bands
            val futures = (0 until bands).map { band ->
                pool.submit {
                    val row = IntArray(out.width)
                    val y0 = band * rowsPerBand
                    val y1 = min(out.height, y0 + rowsPerBand)
                    for (oy in y0 until y1) {
                        renderRow(ctx, out, oy, row, tone)
                        writeRow(oy, row)
                    }
                }
            }
            futures.forEach { it.get() }
        } finally {
            pool.shutdown()
            pool.awaitTermination(1, TimeUnit.SECONDS)
        }
        return out
    }

    private fun size(raw: Raw): Result =
        if (raw.orientation == 6 || raw.orientation == 8) Result(raw.cropH, raw.cropW) else Result(raw.cropW, raw.cropH)

    private class Ctx(val raw: Raw, val pixels: ShortArray, val gains: GainTable)

    /** Lens shading gains per color on a grid of GAIN_BLOCK raw pixels (the maps are very smooth). */
    private class GainTable(val cols: Int, val rows: Int, val r: FloatArray?, val g: FloatArray?, val b: FloatArray?) {
        companion object {
            const val GAIN_BLOCK = 8
            fun build(raw: Raw): GainTable {
                val cols = raw.rawWidth / GAIN_BLOCK + 1
                val rows = raw.rawHeight / GAIN_BLOCK + 1
                fun table(color: Int): FloatArray? {
                    val maps = (0 until 4).filter { raw.cfa[it] == color }.mapNotNull { raw.gainMaps[it] }
                    if (maps.isEmpty()) return null
                    return FloatArray(cols * rows) { i ->
                        val v = ((i / cols) * GAIN_BLOCK + GAIN_BLOCK / 2.0) / raw.rawHeight
                        val h = ((i % cols) * GAIN_BLOCK + GAIN_BLOCK / 2.0) / raw.rawWidth
                        var sum = 0f
                        for (m in maps) sum += m.at(v, h)
                        sum / maps.size
                    }
                }
                return GainTable(cols, rows, table(0), table(1), table(2))
            }
        }
    }

    // ---- Rendering ----

    private fun renderRow(ctx: Ctx, out: Result, oy: Int, row: IntArray, tone: ByteArray) {
        val raw = ctx.raw
        val gt = ctx.gains
        val m = raw.cameraToSrgb
        val wb = raw.wbGains
        val scale = 1f / (raw.white - raw.black)
        val rgb = FloatArray(3)
        val lutMax = tone.size - 1
        for (ox in 0 until out.width) {
            // Output pixel -> pixel of the cropped raw image (DNG orientation: 6 = turn 90° clockwise)
            val cx: Int
            val cy: Int
            when (raw.orientation) {
                6 -> { cx = oy; cy = raw.cropH - 1 - ox }
                8 -> { cx = raw.cropW - 1 - oy; cy = ox }
                3 -> { cx = raw.cropW - 1 - ox; cy = raw.cropH - 1 - oy }
                else -> { cx = ox; cy = oy }
            }
            val x = raw.cropX + cx
            val y = raw.cropY + cy
            demosaic(ctx, x, y, rgb)

            // Lens shading gains, white balance, clip (so blown highlights stay white), color matrix
            val gi = (y / GainTable.GAIN_BLOCK) * gt.cols + x / GainTable.GAIN_BLOCK
            var r = (rgb[0] - raw.black) * scale * wb[0] * (gt.r?.get(gi) ?: 1f)
            var g = (rgb[1] - raw.black) * scale * wb[1] * (gt.g?.get(gi) ?: 1f)
            var b = (rgb[2] - raw.black) * scale * wb[2] * (gt.b?.get(gi) ?: 1f)
            r = r.coerceIn(0f, 1f); g = g.coerceIn(0f, 1f); b = b.coerceIn(0f, 1f)
            val sr = m[0] * r + m[1] * g + m[2] * b
            val sg = m[3] * r + m[4] * g + m[5] * b
            val sb = m[6] * r + m[7] * g + m[8] * b
            val ir = (sr * lutMax).toInt().coerceIn(0, lutMax)
            val ig = (sg * lutMax).toInt().coerceIn(0, lutMax)
            val ib = (sb * lutMax).toInt().coerceIn(0, lutMax)
            row[ox] = (0xFF shl 24) or ((tone[ir].toInt() and 0xFF) shl 16) or ((tone[ig].toInt() and 0xFF) shl 8) or (tone[ib].toInt() and 0xFF)
        }
    }

    /** Raw value with the coordinates clamped to the image (only near the edges). */
    private fun pxClamped(ctx: Ctx, x: Int, y: Int): Float {
        val raw = ctx.raw
        val cx = if (x < 0) 0 else if (x >= raw.rawWidth) raw.rawWidth - 1 else x
        val cy = if (y < 0) 0 else if (y >= raw.rawHeight) raw.rawHeight - 1 else y
        return (ctx.pixels[cy * raw.rawWidth + cx].toInt() and 0xFFFF).toFloat()
    }

    /** Malvar-He-Cutler gradient-corrected linear demosaicing at one pixel (raw values, black not removed). */
    private fun demosaic(ctx: Ctx, x: Int, y: Int, rgb: FloatArray) {
        val raw = ctx.raw
        val w = raw.rawWidth
        if (x < 2 || y < 2 || x >= w - 2 || y >= raw.rawHeight - 2) {
            demosaicEdge(ctx, x, y, rgb)
            return
        }
        val a = ctx.pixels
        val i = y * w + x
        val w2 = 2 * w
        val c = raw.cfa[(y and 1) * 2 + (x and 1)]
        val p = (a[i].toInt() and 0xFFFF).toFloat()
        if (c == 1) {
            val rowColor = raw.cfa[(y and 1) * 2 + ((x + 1) and 1)]
            val diag = ((a[i - w - 1].toInt() and 0xFFFF) + (a[i - w + 1].toInt() and 0xFFFF) + (a[i + w - 1].toInt() and 0xFFFF) + (a[i + w + 1].toInt() and 0xFFFF)).toFloat()
            val l1 = ((a[i - 1].toInt() and 0xFFFF) + (a[i + 1].toInt() and 0xFFFF)).toFloat()
            val l2 = ((a[i - 2].toInt() and 0xFFFF) + (a[i + 2].toInt() and 0xFFFF)).toFloat()
            val v1 = ((a[i - w].toInt() and 0xFFFF) + (a[i + w].toInt() and 0xFFFF)).toFloat()
            val v2 = ((a[i - w2].toInt() and 0xFFFF) + (a[i + w2].toInt() and 0xFFFF)).toFloat()
            val horiz = (5f * p + 4f * l1 - l2 - diag + 0.5f * v2) / 8f
            val vert = (5f * p + 4f * v1 - v2 - diag + 0.5f * l2) / 8f
            rgb[1] = p
            if (rowColor == 0) { rgb[0] = horiz; rgb[2] = vert } else { rgb[2] = horiz; rgb[0] = vert }
        } else {
            val cross = ((a[i - 1].toInt() and 0xFFFF) + (a[i + 1].toInt() and 0xFFFF) + (a[i - w].toInt() and 0xFFFF) + (a[i + w].toInt() and 0xFFFF)).toFloat()
            val far = ((a[i - 2].toInt() and 0xFFFF) + (a[i + 2].toInt() and 0xFFFF) + (a[i - w2].toInt() and 0xFFFF) + (a[i + w2].toInt() and 0xFFFF)).toFloat()
            val diag = ((a[i - w - 1].toInt() and 0xFFFF) + (a[i - w + 1].toInt() and 0xFFFF) + (a[i + w - 1].toInt() and 0xFFFF) + (a[i + w + 1].toInt() and 0xFFFF)).toFloat()
            val green = (4f * p + 2f * cross - far) / 8f
            val other = (6f * p + 2f * diag - 1.5f * far) / 8f
            rgb[1] = green
            if (c == 0) { rgb[0] = p; rgb[2] = other } else { rgb[2] = p; rgb[0] = other }
        }
    }

    /** The same near the image edges, with clamped coordinates. */
    private fun demosaicEdge(ctx: Ctx, x: Int, y: Int, rgb: FloatArray) {
        val raw = ctx.raw
        fun px(xx: Int, yy: Int) = pxClamped(ctx, xx, yy)
        val c = raw.cfa[(y and 1) * 2 + (x and 1)]
        val p = px(x, y)
        if (c == 1) {
            val rowColor = raw.cfa[(y and 1) * 2 + ((x + 1) and 1)]
            val diag = px(x - 1, y - 1) + px(x + 1, y - 1) + px(x - 1, y + 1) + px(x + 1, y + 1)
            val horiz = (5f * p + 4f * (px(x - 1, y) + px(x + 1, y)) - (px(x - 2, y) + px(x + 2, y)) - diag + 0.5f * (px(x, y - 2) + px(x, y + 2))) / 8f
            val vert = (5f * p + 4f * (px(x, y - 1) + px(x, y + 1)) - (px(x, y - 2) + px(x, y + 2)) - diag + 0.5f * (px(x - 2, y) + px(x + 2, y))) / 8f
            rgb[1] = p
            if (rowColor == 0) { rgb[0] = horiz; rgb[2] = vert } else { rgb[2] = horiz; rgb[0] = vert }
        } else {
            val cross = px(x - 1, y) + px(x + 1, y) + px(x, y - 1) + px(x, y + 1)
            val far = px(x - 2, y) + px(x + 2, y) + px(x, y - 2) + px(x, y + 2)
            val diag = px(x - 1, y - 1) + px(x + 1, y - 1) + px(x - 1, y + 1) + px(x + 1, y + 1)
            rgb[1] = (4f * p + 2f * cross - far) / 8f
            val other = (6f * p + 2f * diag - 1.5f * far) / 8f
            if (c == 0) { rgb[0] = p; rgb[2] = other } else { rgb[2] = p; rgb[0] = other }
        }
    }

    /** Linear 0..1 (4096 steps) -> 8-bit sRGB with a gentle contrast curve, close to a default RAW rendering. */
    private fun toneLut(): ByteArray {
        val lut = ByteArray(4096)
        for (i in lut.indices) {
            val lin = i / 4095.0
            val s = if (lin <= 0.0031308) 12.92 * lin else 1.055 * lin.pow(1 / 2.4) - 0.055
            val smooth = s * s * (3 - 2 * s)
            val v = (s * 0.7 + smooth * 0.3).coerceIn(0.0, 1.0)
            lut[i] = (v * 255 + 0.5).toInt().toByte()
        }
        return lut
    }

    // ---- DNG / TIFF parsing ----

    private class Entry(val type: Int, val count: Int, val valueOffset: Int)

    private fun parse(d: ByteArray): Raw? = try {
        parseOrThrow(d)
    } catch (e: Exception) {
        null
    }

    private fun parseOrThrow(d: ByteArray): Raw? {
        if (d.size < 8) return null
        val le = when {
            d[0] == 'I'.code.toByte() && d[1] == 'I'.code.toByte() -> true
            d[0] == 'M'.code.toByte() && d[1] == 'M'.code.toByte() -> false
            else -> return null
        }
        val buf = ByteBuffer.wrap(d).order(if (le) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
        val ifd = buf.getInt(4)
        val n = buf.getShort(ifd).toInt() and 0xFFFF
        val tags = HashMap<Int, Entry>()
        for (i in 0 until n) {
            val e = ifd + 2 + i * 12
            val tag = buf.getShort(e).toInt() and 0xFFFF
            val type = buf.getShort(e + 2).toInt() and 0xFFFF
            val count = buf.getInt(e + 4)
            val size = typeSize(type) * count
            tags[tag] = Entry(type, count, if (size <= 4) e + 8 else buf.getInt(e + 8))
        }

        fun ints(tag: Int): IntArray? {
            val t = tags[tag] ?: return null
            return IntArray(t.count) { i ->
                when (t.type) {
                    1, 7 -> d[t.valueOffset + i].toInt() and 0xFF
                    3 -> buf.getShort(t.valueOffset + i * 2).toInt() and 0xFFFF
                    4 -> buf.getInt(t.valueOffset + i * 4)
                    else -> return null
                }
            }
        }
        fun reals(tag: Int): DoubleArray? {
            val t = tags[tag] ?: return null
            return DoubleArray(t.count) { i ->
                when (t.type) {
                    3 -> (buf.getShort(t.valueOffset + i * 2).toInt() and 0xFFFF).toDouble()
                    4 -> (buf.getInt(t.valueOffset + i * 4).toLong() and 0xFFFFFFFFL).toDouble()
                    5 -> {
                        val num = buf.getInt(t.valueOffset + i * 8).toLong() and 0xFFFFFFFFL
                        val den = buf.getInt(t.valueOffset + i * 8 + 4).toLong() and 0xFFFFFFFFL
                        if (den == 0L) 0.0 else num.toDouble() / den
                    }
                    10 -> {
                        val num = buf.getInt(t.valueOffset + i * 8)
                        val den = buf.getInt(t.valueOffset + i * 8 + 4)
                        if (den == 0) 0.0 else num.toDouble() / den
                    }
                    11 -> buf.getFloat(t.valueOffset + i * 4).toDouble()
                    12 -> buf.getDouble(t.valueOffset + i * 8)
                    else -> return null
                }
            }
        }

        // Only what DngCreator writes: one uncompressed 16-bit CFA image in IFD0 with contiguous strips
        if (ints(262)?.firstOrNull() != 32803) return null
        if (ints(259)?.firstOrNull() != 1) return null
        if (ints(258)?.firstOrNull() != 16) return null
        if ((ints(277)?.firstOrNull() ?: 1) != 1) return null
        val width = ints(256)?.firstOrNull() ?: return null
        val height = ints(257)?.firstOrNull() ?: return null
        val offsets = ints(273) ?: return null
        val counts = ints(279) ?: return null
        val rowBytes = width * 2
        val start = offsets[0]
        for (i in offsets.indices) {
            if (i > 0 && offsets[i] != offsets[i - 1] + counts[i - 1]) return null
        }
        if (start.toLong() + rowBytes.toLong() * height > d.size) return null

        val repeat = ints(33421) ?: intArrayOf(2, 2)
        if (repeat[0] != 2 || repeat[1] != 2) return null
        val pattern = ints(33422) ?: return null
        if (pattern.size != 4 || pattern.any { it !in 0..2 }) return null

        val black = reals(50714)?.average()?.toFloat() ?: 0f
        val white = reals(50717)?.firstOrNull()?.toFloat() ?: 65535f
        if (white <= black) return null
        val origin = reals(50719) ?: doubleArrayOf(0.0, 0.0)
        val cropSize = reals(50720) ?: doubleArrayOf(width.toDouble(), height.toDouble())
        val cropX = origin[0].toInt().coerceIn(0, width - 1)
        val cropY = origin[1].toInt().coerceIn(0, height - 1)
        val cropW = cropSize[0].toInt().coerceIn(1, width - cropX)
        val cropH = cropSize[1].toInt().coerceIn(1, height - cropY)
        val orientation = ints(274)?.firstOrNull() ?: 1

        val neutral = reals(50728) ?: return null
        val cm1 = reals(50721) ?: return null
        val cm2 = reals(50722)
        val cc1 = reals(50723) ?: identity()
        val cc2 = reals(50724) ?: identity()
        val fm1 = reals(50964)
        val fm2 = reals(50965)
        val illum1 = ints(50778)?.firstOrNull() ?: 21
        val illum2 = ints(50779)?.firstOrNull() ?: 17
        val color = cameraColor(neutral, cm1, cm2, cc1, cc2, fm1, fm2, illum1, illum2) ?: return null

        val gainMaps = arrayOfNulls<GainMap>(4)
        tags[51009]?.let { t -> parseGainMaps(d, t.valueOffset, t.count, gainMaps) }

        return Raw(
            data = d, dataOffset = start, rawWidth = width, rawHeight = height, littleEndian = le,
            cfa = pattern, black = black, white = white,
            cropX = cropX, cropY = cropY, cropW = cropW, cropH = cropH, orientation = orientation,
            cameraToSrgb = color.first, wbGains = color.second, gainMaps = gainMaps
        )
    }

    private fun typeSize(type: Int) = when (type) {
        1, 2, 6, 7 -> 1
        3, 8 -> 2
        4, 9, 11 -> 4
        5, 10, 12 -> 8
        else -> 1
    }

    /** OpcodeList2 (always big-endian): GainMap opcodes (id 9) on single CFA sites (pitch 2). */
    private fun parseGainMaps(d: ByteArray, offset: Int, length: Int, into: Array<GainMap?>) {
        val b = ByteBuffer.wrap(d, offset, length).order(ByteOrder.BIG_ENDIAN)
        var p = offset
        val count = b.getInt(p); p += 4
        repeat(count) {
            val id = b.getInt(p)
            val bytes = b.getInt(p + 12)
            val q = p + 16
            if (id == 9) {
                val top = b.getInt(q)
                val left = b.getInt(q + 4)
                val rowPitch = b.getInt(q + 24)
                val colPitch = b.getInt(q + 28)
                val pointsV = b.getInt(q + 32)
                val pointsH = b.getInt(q + 36)
                val spacingV = b.getDouble(q + 40)
                val spacingH = b.getDouble(q + 48)
                val originV = b.getDouble(q + 56)
                val originH = b.getDouble(q + 64)
                val mapPlanes = b.getInt(q + 72)
                if (rowPitch == 2 && colPitch == 2 && mapPlanes == 1 && pointsV >= 1 && pointsH >= 1 && spacingV > 0 && spacingH > 0) {
                    val gains = FloatArray(pointsV * pointsH) { i -> b.getFloat(q + 76 + i * 4) }
                    into[(top and 1) * 2 + (left and 1)] = GainMap(pointsV, pointsH, spacingV, spacingH, originV, originH, gains)
                }
            }
            p = q + bytes
        }
    }

    // ---- Color (DNG specification, chapter 6, simplified) ----

    private fun identity() = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)

    private fun temperatureOf(illuminant: Int): Double = when (illuminant) {
        17 -> 2856.0   // Standard light A
        21 -> 6504.0   // D65
        20 -> 5503.0   // D55
        22 -> 7504.0   // D75
        23 -> 5003.0   // D50
        24 -> 3200.0   // ISO studio tungsten
        2, 3 -> 2856.0 // Tungsten, fluorescent approximated
        1, 4, 9 -> 5500.0
        10 -> 6500.0
        11 -> 7500.0
        else -> 5000.0
    }

    /**
     * White-balance gains and the matrix from white-balanced camera RGB to linear sRGB (D65),
     * interpolating the two calibrations by the color temperature of the as-shot neutral.
     */
    private fun cameraColor(
        neutral: DoubleArray, cm1: DoubleArray, cm2: DoubleArray?, cc1: DoubleArray, cc2: DoubleArray,
        fm1: DoubleArray?, fm2: DoubleArray?, illum1: Int, illum2: Int
    ): Pair<FloatArray, FloatArray>? {
        if (neutral.size != 3 || cm1.size != 9) return null
        val t1 = temperatureOf(illum1)
        val t2 = temperatureOf(illum2)
        var weight = 0.5
        if (cm2 != null && cm2.size == 9 && t1 != t2) {
            repeat(6) {
                val cm = mul(lerp(cc1, cc2, weight), lerp(cm1, cm2, weight))
                val xyz = mulVec(invert(cm) ?: return null, neutral)
                val sum = xyz[0] + xyz[1] + xyz[2]
                if (sum <= 0) return@repeat
                val cct = mccamy(xyz[0] / sum, xyz[1] / sum).coerceIn(2000.0, 12000.0)
                weight = ((1 / cct - 1 / t2) / (1 / t1 - 1 / t2)).coerceIn(0.0, 1.0)
            }
        } else weight = 1.0

        val cc = lerp(cc1, cc2, weight)
        val ccInv = invert(cc) ?: return null
        val refNeutral = mulVec(ccInv, neutral)
        if (refNeutral.any { it <= 0 }) return null
        val camToXyz: DoubleArray = if (fm1 != null && fm1.size == 9) {
            val fm = if (fm2 != null && fm2.size == 9) lerp(fm1, fm2, weight) else fm1
            // FM * D * inverse(CC), D maps the reference neutral to 1; the WB gains below already do D
            mul(fm, ccInv)
        } else {
            // Without a forward matrix: inverse of the color matrix, adapted from the scene white to D50
            val cm = mul(cc, if (cm2 != null && cm2.size == 9) lerp(cm1, cm2, weight) else cm1)
            val inv = invert(cm) ?: return null
            // Scale so that the neutral maps to D50 white luminance; good enough for a preview
            val w = mulVec(inv, neutral)
            val d50 = doubleArrayOf(0.9642, 1.0, 0.8249)
            val adapt = doubleArrayOf(d50[0] / w[0], 0.0, 0.0, 0.0, d50[1] / w[1], 0.0, 0.0, 0.0, d50[2] / w[2])
            mul(mul(adapt, inv), doubleArrayOf(neutral[0], 0.0, 0.0, 0.0, neutral[1], 0.0, 0.0, 0.0, neutral[2]))
        }
        // XYZ (D50) -> linear sRGB (D65), Bradford adaptation
        val xyzToSrgb = doubleArrayOf(
            3.1338561, -1.6168667, -0.4906146,
            -0.9787684, 1.9161415, 0.0334540,
            0.0719453, -0.2289914, 1.4052427
        )
        val m = mul(xyzToSrgb, camToXyz)
        val gains = FloatArray(3) { (1.0 / refNeutral[it]).toFloat() }
        // Normalize so that the smallest gain is 1 (clipped highlights then stay white)
        val minGain = gains.minOrNull() ?: 1f
        for (i in 0..2) gains[i] /= minGain
        // The neutral must come out white after the gains: rescale the matrix rows to map (1,1,1) to (1,1,1)
        val white = mulVec(m, doubleArrayOf(1.0, 1.0, 1.0))
        val maxWhite = white.maxOrNull() ?: 1.0
        val out = FloatArray(9) { (m[it] / maxWhite).toFloat() }
        return out to gains
    }

    private fun mccamy(x: Double, y: Double): Double {
        val n = (x - 0.3320) / (0.1858 - y)
        return 449 * n * n * n + 3525 * n * n + 6823.3 * n + 5520.33
    }

    private fun lerp(a: DoubleArray, b: DoubleArray, w: Double) = DoubleArray(9) { a[it] * w + b[it] * (1 - w) }

    private fun mul(a: DoubleArray, b: DoubleArray) = DoubleArray(9) { i ->
        val r = i / 3
        val c = i % 3
        a[r * 3] * b[c] + a[r * 3 + 1] * b[3 + c] + a[r * 3 + 2] * b[6 + c]
    }

    private fun mulVec(a: DoubleArray, v: DoubleArray) = DoubleArray(3) { r -> a[r * 3] * v[0] + a[r * 3 + 1] * v[1] + a[r * 3 + 2] * v[2] }

    private fun invert(m: DoubleArray): DoubleArray? {
        val det = m[0] * (m[4] * m[8] - m[5] * m[7]) - m[1] * (m[3] * m[8] - m[5] * m[6]) + m[2] * (m[3] * m[7] - m[4] * m[6])
        if (kotlin.math.abs(det) < 1e-12) return null
        val inv = doubleArrayOf(
            m[4] * m[8] - m[5] * m[7], m[2] * m[7] - m[1] * m[8], m[1] * m[5] - m[2] * m[4],
            m[5] * m[6] - m[3] * m[8], m[0] * m[8] - m[2] * m[6], m[2] * m[3] - m[0] * m[5],
            m[3] * m[7] - m[4] * m[6], m[1] * m[6] - m[0] * m[7], m[0] * m[4] - m[1] * m[3]
        )
        return DoubleArray(9) { inv[it] / det }
    }
}
