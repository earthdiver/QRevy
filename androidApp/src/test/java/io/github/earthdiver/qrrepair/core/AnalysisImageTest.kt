package io.github.earthdiver.qrrepair.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

/** The local-contrast analysis image is derived on demand and never replaces the source pixels. */
class AnalysisImageTest {
    private val image = LumaImage(64, 64, IntArray(64 * 64) { i -> ((i % 64) * 3 + if ((i / 64 + i % 64) % 8 < 4) 0 else 40) })

    @Test fun sourceImageIsAnalyzedUnlessLocalContrastSamplingIsOn() {
        assertSame(image, PreprocessSettings().analysisImage(image))
        val source = image.pixels.copyOf()
        val corrected = PreprocessSettings(localContrastSampling = true).analysisImage(image)
        assertNotSame(image, corrected)
        assertArrayEquals(LocalGridSearch.normalize(image, false, RecoveryCancellation.NONE).pixels, corrected.pixels)
        assertArrayEquals(source, image.pixels)
    }

    @Test fun repeatedAnalysisOfTheSamePixelsReusesTheCorrectedImage() {
        val settings = PreprocessSettings(localContrastSampling = true)
        val first = settings.analysisImage(image)
        assertSame(first, settings.analysisImage(LumaImage(image.width, image.height, image.pixels.copyOf())))
    }

    @Test fun reusedCorrectedPixelsKeepTheColorsOfTheImageBeingAnalyzed() {
        val settings = PreprocessSettings(localContrastSampling = true)
        val red = LumaImage(image.width, image.height, image.pixels, IntArray(image.pixels.size) { 0xff0000 })
        val green = LumaImage(image.width, image.height, image.pixels.copyOf(), IntArray(image.pixels.size) { 0x00ff00 })
        val first = settings.analysisImage(red)
        val second = settings.analysisImage(green)
        assertArrayEquals(first.pixels, second.pixels)
        assertSame(green.rgbPixels, second.rgbPixels)
        assertSame(red.rgbPixels, settings.analysisImage(red).rgbPixels)
    }

    @Test fun unsupportedImagesAreAnalyzedUnchanged() {
        val tiny = LumaImage(10, 10, IntArray(100) { it })
        assertSame(tiny, PreprocessSettings(localContrastSampling = true).analysisImage(tiny))
    }
}
