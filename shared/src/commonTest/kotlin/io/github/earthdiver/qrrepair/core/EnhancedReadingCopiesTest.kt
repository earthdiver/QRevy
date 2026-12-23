package io.github.earthdiver.qrrepair.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Enhanced copies for standard readers are derived on demand and never alter the source image. */
class EnhancedReadingCopiesTest {
    private val image = LumaImage(120, 80, IntArray(120 * 80) { i -> if ((i % 120 / 10 + i / 120 / 10) % 2 == 0) 40 else 200 })

    @Test fun copiesUseFixedFiltersAndScalesWithoutChangingTheSource() {
        val source = image.pixels.copyOf()
        val copies = EnhancedReadingCopies.copies(image)
        // Three tones at three scales, without the unchanged original at full size.
        assertEquals(8, copies.size)
        assertEquals(copies.map { it.label }.distinct().size, copies.size)
        val sizes = copies.map { it.create(RecoveryCancellation.NONE) }.map { it.width to it.height }.distinct().toSet()
        assertEquals(setOf(120 to 80, 90 to 60, 60 to 40), sizes)
        assertContentEquals(source, image.pixels)
    }

    @Test fun reductionAveragesAreasAndSmallResultsAreSkipped() {
        val half = EnhancedReadingCopies.downscale(LumaImage(4, 2, intArrayOf(0, 100, 200, 200, 0, 100, 0, 0)), 2, 1, RecoveryCancellation.NONE)
        assertContentEquals(intArrayOf(50, 100), half.pixels)
        val small = LumaImage(30, 30, IntArray(900) { 128 })
        assertTrue(EnhancedReadingCopies.copies(small).all { it.label.endsWith("%").not() || it.label.endsWith("75%") })
    }

    @Test fun halfSizeCopiesAverageLuminanceAndColorAndNeedRoomForASymbol() {
        val rgb = IntArray(60 * 44) { if (it % 2 == 0) 0x204060 else 0x406080 }
        val half = EnhancedReadingCopies.halfSize(LumaImage(60, 44, IntArray(60 * 44) { if (it % 2 == 0) 40 else 60 }, rgb), RecoveryCancellation.NONE)
        assertEquals(30 to 22, half.width to half.height)
        assertTrue(half.pixels.all { it == 50 })
        assertTrue(half.rgbPixels!!.all { it == 0x305070 })
        assertTrue(EnhancedReadingCopies.supportsHalfSize(LumaImage(42, 42, IntArray(42 * 42))))
        assertTrue(!EnhancedReadingCopies.supportsHalfSize(LumaImage(40, 300, IntArray(40 * 300))))
    }

    @Test fun gammaKeepsOrderAndEndpoints() {
        val ramp = LumaImage(256, 1, IntArray(256) { it })
        for ((exponent, darker) in listOf(.6 to false, 2.6 to true)) {
            val adjusted = EnhancedReadingCopies.gamma(ramp, exponent, RecoveryCancellation.NONE).pixels
            assertTrue((1 until 256).all { adjusted[it] >= adjusted[it - 1] })
            assertEquals(0, adjusted[0]); assertEquals(255, adjusted[255])
            assertEquals(darker, adjusted[128] < 128)
        }
    }
}
