package dev.oragent.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ImageAttachmentLoaderTest {

    @Test
    fun sampleSizeSmallImageIsOne() {
        assertEquals(1, computeSampleSize(800, 600, 1536))
        assertEquals(1, computeSampleSize(1536, 1536, 1536))
    }

    @Test
    fun sampleSizeTallGalaxyScreenshot() {
        assertEquals(2, computeSampleSize(1440, 3120, 1536))
    }

    @Test
    fun sampleSizeWideCameraPhoto() {
        assertEquals(2, computeSampleSize(4000, 3000, 1536))
    }

    @Test
    fun sampleSizeInvalidDimensionsIsOne() {
        assertEquals(1, computeSampleSize(0, 0, 1536))
        assertEquals(1, computeSampleSize(-10, 200, 1536))
        assertEquals(1, computeSampleSize(100, 100, 0))
    }

    @Test
    fun scaledDimensionsKeepSmallImageUnchanged() {
        assertEquals(800 to 600, computeScaledDimensions(800, 600, 1536))
        assertEquals(1536 to 1536, computeScaledDimensions(1536, 1536, 1536))
    }

    @Test
    fun scaledDimensionsTallGalaxyScreenshot() {
        assertEquals(709 to 1536, computeScaledDimensions(1440, 3120, 1536))
    }

    @Test
    fun scaledDimensionsWideCameraPhoto() {
        assertEquals(1536 to 1152, computeScaledDimensions(4000, 3000, 1536))
    }

    @Test
    fun scaledDimensionsInvalidDimensionsReturnInput() {
        assertEquals(0 to 0, computeScaledDimensions(0, 0, 1536))
        assertEquals(-5 to 10, computeScaledDimensions(-5, 10, 1536))
    }

    @Test
    fun scaledDimensionsNeverProducesZero() {
        val (width, height) = computeScaledDimensions(1, 5000, 1536)
        assertEquals(1536, maxOf(width, height))
        assertEquals(1, width)
        assertEquals(1536, height)
    }
}
