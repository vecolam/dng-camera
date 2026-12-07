package com.vecolam.dngcamera.data

import org.junit.Assert.assertEquals
import org.junit.Test

class PhotoFileNameTest {

    @Test
    fun buildsStartAppTagAndRest() {
        assertEquals("SM-S911B-dngcam-20261207_143012.dng", PhotoFileName.build("SM-S911B", "20261207_143012"))
        assertEquals(
            "ELE-L29-dngcam-20261207_143012_AEB_1of3.dng",
            PhotoFileName.build("ELE-L29", "20261207_143012_AEB_1of3")
        )
    }

    @Test
    fun sanitizeReplacesCharactersFileSystemsRefuse() {
        assertEquals("My_S23_cam", PhotoFileName.sanitize("My/S23:cam"))
        assertEquals("a_b_c_d", PhotoFileName.sanitize("a*b?c|d"))
    }

    @Test
    fun sanitizeTrimsEdgesAndLength() {
        assertEquals("Galaxy S23", PhotoFileName.sanitize("  Galaxy S23 - "))
        assertEquals("", PhotoFileName.sanitize(" .. "))
        assertEquals(PhotoFileName.MAX_START_LENGTH, PhotoFileName.sanitize("x".repeat(100)).length)
    }
}
