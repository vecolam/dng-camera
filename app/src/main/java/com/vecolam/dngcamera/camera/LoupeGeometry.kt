package com.vecolam.dngcamera.camera

import androidx.compose.ui.geometry.Offset
import kotlin.math.max
import kotlin.math.min

/**
 * Size and position of the 1:1 loupe. The spot it looks at and the window that shows it are two things: the window
 * always stays whole in the viewfinder, the spot may lie anywhere up to the very edge of the picture.
 */
object LoupeGeometry {
    /** Loupe diameter as a share of the viewfinder's shorter side, the same on every phone whatever its display density. */
    const val VIEWFINDER_FRACTION = 0.40f

    fun diameter(viewWidth: Int, viewHeight: Int): Float = VIEWFINDER_FRACTION * min(viewWidth, viewHeight)

    /** [point] moved into the picture. */
    fun insideView(point: Offset, viewWidth: Int, viewHeight: Int): Offset =
        Offset(point.x.coerceIn(0f, viewWidth.toFloat()), point.y.coerceIn(0f, viewHeight.toFloat()))

    /** Center of the loupe window for the spot [point]: on the spot, or as close to it as a whole window fits. */
    fun windowCenter(point: Offset, radius: Float, viewWidth: Int, viewHeight: Int): Offset = Offset(
        point.x.coerceIn(radius, max(radius, viewWidth - radius)),
        point.y.coerceIn(radius, max(radius, viewHeight - radius))
    )

    /**
     * Start of a measured stretch of [length] in the middle of a crop of [cropSize]; moved only as much as needed to
     * stay on the picture ([imageStart] to [imageEnd] in the crop), so the empty part beyond its edge is never measured.
     */
    fun measuredStart(cropSize: Int, length: Int, imageStart: Int, imageEnd: Int): Int =
        ((cropSize - length) / 2).coerceIn(imageStart, max(imageStart, imageEnd - length))
}
