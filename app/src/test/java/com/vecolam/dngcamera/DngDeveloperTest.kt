package com.vecolam.dngcamera

import com.vecolam.dngcamera.data.DngDeveloper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * Develops a real DNG from the app when DNG_SAMPLE points to one (not part of the repository),
 * and writes the result next to it as PNG for a visual check.
 */
class DngDeveloperTest {

    @Test
    fun developsSampleDng() {
        val path = System.getenv("DNG_SAMPLE")
        assumeTrue("Set DNG_SAMPLE to a DNG from the app", path != null && File(path).exists())
        val bytes = File(path!!).readBytes()
        val size = DngDeveloper.outputSize(bytes)
        assertNotNull(size)
        val image = BufferedImage(size!!.width, size.height, BufferedImage.TYPE_INT_RGB)
        val started = System.currentTimeMillis()
        val result = DngDeveloper.develop(bytes) { y, row -> synchronized(image) { image.setRGB(0, y, row.size, 1, row, 0, row.size) } }
        println("DngDeveloper: ${size.width}x${size.height} in ${System.currentTimeMillis() - started} ms")
        assertEquals(size.width, result!!.width)
        ImageIO.write(image, "png", File("$path.png"))
    }

    @Test
    fun rejectsNonDng() {
        assertEquals(null, DngDeveloper.outputSize(ByteArray(100)))
    }
}
