package com.vecolam.dngcamera.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class UpdateCheckerTest {

    private fun release(
        tag: String,
        url: String = "https://github.com/vecolam/dng-camera/releases/download/$tag/dngcamera.apk",
        draft: Boolean = false
    ) = """{"tag_name":"$tag","draft":$draft,"prerelease":true,"body":"- Change in $tag","assets":[{"browser_download_url":"$url"}]}"""

    @Test
    fun versionsAreComparedAsNumbers() {
        assertTrue(UpdateChecker.isNewer("0.13.10", "0.13.9"))
        assertTrue(UpdateChecker.isNewer("1.0.0", "0.99.99"))
        assertFalse(UpdateChecker.isNewer("0.13.1", "0.13.1"))
        assertFalse(UpdateChecker.isNewer("0.13.0", "0.13.1"))
        assertFalse(UpdateChecker.isNewer("nightly", "0.13.1"))
        assertFalse(UpdateChecker.isNewer("0.13.1", ""))
    }

    @Test
    fun highestPreReleaseWinsRegardlessOfOrder() {
        val found = UpdateChecker.newestRelease("[${release("v0.9.0")},${release("v0.14.0")},${release("v0.13.1")}]")
        assertEquals("0.14.0", found?.version)
        assertEquals("- Change in v0.14.0", found?.notes)
    }

    @Test
    fun draftsForeignLinksAndReleasesWithoutApkAreSkipped() {
        assertNull(UpdateChecker.newestRelease("[]"))
        assertNull(UpdateChecker.newestRelease("[${release("v2.0.0", draft = true)}]"))
        assertNull(UpdateChecker.newestRelease("[${release("v2.0.0", url = "https://example.com/dngcamera.apk")}]"))
        assertNull(UpdateChecker.newestRelease("""[{"tag_name":"v2.0.0","assets":[]}]"""))
    }
}
