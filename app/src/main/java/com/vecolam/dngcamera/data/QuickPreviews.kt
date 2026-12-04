package com.vecolam.dngcamera.data

import android.graphics.Bitmap

/**
 * The viewfinder image from the moment of a shot, shown in the viewer at once while the DNG preview is being
 * prepared (that takes seconds). Kept in RAM only for the last few photos; the photo itself is never affected.
 */
object QuickPreviews {
    private const val MAX_ENTRIES = 3
    private val map = LinkedHashMap<String, Bitmap>(MAX_ENTRIES + 1, 0.75f, true)

    @Synchronized
    fun put(key: String, bitmap: Bitmap) {
        map[key] = bitmap
        while (map.size > MAX_ENTRIES) map.remove(map.keys.first())
    }

    @Synchronized
    fun get(key: String?): Bitmap? = key?.let { map[it] }

    @Synchronized
    fun clear() = map.clear()
}
