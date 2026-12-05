package com.vecolam.dngcamera.camera

import android.content.Context
import java.util.Locale
import kotlin.math.abs

/**
 * Learned pairs "distance autofocus reported -> manual distance with the same loupe sharpness", per lens.
 *
 * Some phones report an autofocus distance that manual focus can't use as it is (S23 3x: the sharp manual
 * position is often 0.5-1 dpt farther than the reported one, and it varies). Every clean search by the loupe image
 * teaches a pair; the check after an autofocus then tries the learned position first. It is always verified by the
 * image, never used blindly (the offset changes with temperature and between focus searches).
 * Device specific, so it is kept apart from the settings backup.
 */
class FocusMatchMemory(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Manual distance matching [reported] on lens [lensKey], or null when nothing was learned yet. */
    fun predict(lensKey: String, reported: Float): Float? {
        val points = load(lensKey)
        if (points.isEmpty()) return null
        return reported + offsetAt(points, reported)
    }

    fun learn(lensKey: String, reported: Float, manual: Float) {
        val points = load(lensKey).filter { abs(it.first - reported) > SAME_DISTANCE_DPT } + (reported to manual)
        prefs.edit().putString(KEY_PREFIX + lensKey, encode(points.takeLast(MAX_POINTS))).apply()
    }

    private fun load(lensKey: String): List<Pair<Float, Float>> = decode(prefs.getString(KEY_PREFIX + lensKey, null))

    companion object {
        private const val PREFS = "focus_match"
        // "lens2_": pairs saved by the first version (learned from autofocus beyond the lens limit too) are ignored
        private const val KEY_PREFIX = "lens2_"
        /** A new pair replaces an older one this close to it (the newest is the most valid: temperature, wear). */
        const val SAME_DISTANCE_DPT = 0.25f
        const val MAX_POINTS = 24

        /** Offset (manual - reported) at [reported]: linear between the learned points, the nearest one outside them. */
        fun offsetAt(points: List<Pair<Float, Float>>, reported: Float): Float {
            val sorted = points.sortedBy { it.first }
            val first = sorted.first()
            val last = sorted.last()
            if (reported <= first.first) return first.second - first.first
            if (reported >= last.first) return last.second - last.first
            val upperIndex = sorted.indexOfFirst { it.first >= reported }
            val lo = sorted[upperIndex - 1]
            val hi = sorted[upperIndex]
            val t = (reported - lo.first) / (hi.first - lo.first)
            val loOffset = lo.second - lo.first
            val hiOffset = hi.second - hi.first
            return loOffset + (hiOffset - loOffset) * t
        }

        fun encode(points: List<Pair<Float, Float>>): String =
            points.joinToString(";") { String.format(Locale.US, "%.4f:%.4f", it.first, it.second) }

        fun decode(text: String?): List<Pair<Float, Float>> =
            text.orEmpty().split(';').mapNotNull { item ->
                val parts = item.split(':')
                val r = parts.getOrNull(0)?.toFloatOrNull()
                val m = parts.getOrNull(1)?.toFloatOrNull()
                if (r != null && m != null) r to m else null
            }
    }
}
