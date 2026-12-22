package io.github.earthdiver.qrrepair.ui

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import io.github.earthdiver.qrrepair.ImageImportController
import io.github.earthdiver.qrrepair.R
import io.github.earthdiver.qrrepair.imageOrientationTransform
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Small crops of a reduced image are read from the original pixels. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OriginalCropTest {
    private val activity get() = Robolectric.buildActivity(Activity::class.java).setup().get().apply { setTheme(R.style.AppTheme) }

    /** A distinct color for each pixel, so a crop shows exactly which pixels it holds. */
    private fun coded(width: Int, height: Int): Bitmap = Bitmap.createBitmap(IntArray(width * height) { i ->
        val x = i % width; val y = i / width
        Color.rgb(x and 255, y and 255, ((x shr 8) shl 4) or (y shr 8))
    }, width, height, Bitmap.Config.ARGB_8888)

    private class Fake(private val full: Bitmap, override val sample: Int) : OriginalPixels {
        override val width = full.width
        override val height = full.height
        val regions = mutableListOf<Rect>()
        override fun decode(region: Rect): Bitmap? {
            regions += Rect(region)
            return Bitmap.createBitmap(full, region.left, region.top, region.width(), region.height())
        }
    }

    private fun pixels(bitmap: Bitmap) = IntArray(bitmap.width * bitmap.height).also {
        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }

    @Test fun selectionEdgesAreRoundedInwardWithinTheImage() {
        assertEquals(Rect(201, 402, 801, 1000), OriginalCrop.inward(200.6, 401.4, 801.2, 1000.4, 4000, 3000))
        // Roundoff does not drop a pixel on an exact edge.
        assertEquals(Rect(200, 400, 800, 1000), OriginalCrop.inward(200.0000001, 399.9999999, 799.9999999, 1000.0000001, 4000, 3000))
        assertEquals(Rect(0, 0, 4000, 3000), OriginalCrop.inward(-3.0, -1.5, 4002.0, 3001.0, 4000, 3000))
        assertNull(OriginalCrop.inward(10.2, 10.0, 10.8, 20.0, 4000, 3000))
        assertTrue(OriginalCrop.fits(Rect(0, 0, 1800, 1800)))
        assertTrue(!OriginalCrop.fits(Rect(0, 0, 1801, 10)))
    }

    @Test fun aSmallSelectionIsReadFromTheOriginalAtFullResolution() {
        val full = coded(4000, 3000)
        val shown = Bitmap.createScaledBitmap(full, 2000, 1500, true)
        val original = Fake(full, 2)
        val editor = ImageAdjustmentEditor(activity, shown, onCancel = {}, onApply = {}, automaticFrame = null, originalPixels = original)
        try {
            editor.preview.restoreCrop(RectF(100.3f, 200.7f, 400.6f, 500.2f))
            val crop = editor.createCrop()
            assertEquals(listOf(Rect(201, 402, 801, 1000)), original.regions)
            assertEquals(600 to 598, crop.width to crop.height)
            assertArrayEquals(pixels(Bitmap.createBitmap(full, 201, 402, 600, 598)), pixels(crop))
            crop.recycle()
            // A selection beyond the analysis size of the original keeps the shown image.
            editor.preview.restoreCrop(RectF(0f, 0f, 1000f, 400f))
            val wide = editor.createCrop()
            assertEquals(1, original.regions.size)
            assertEquals(1000 to 400, wide.width to wide.height)
            wide.recycle()
        } finally { editor.dispose(); shown.recycle(); full.recycle() }
    }

    @Test fun aRotatedSelectionIsRenderedFromTheOriginal() {
        // A dark square at original pixels 1000..1099 × 300..399, shown at half resolution.
        val full = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
            android.graphics.Canvas(this).drawRect(1000f, 300f, 1100f, 400f, android.graphics.Paint().apply { color = Color.BLACK })
        }
        val shown = Bitmap.createScaledBitmap(full, 800, 600, true)
        val original = Fake(full, 2)
        val editor = ImageAdjustmentEditor(activity, shown, onCancel = {}, onApply = {}, automaticFrame = null, originalPixels = original)
        try {
            editor.restoreState(android.os.Bundle().apply { putFloat("rotation", 90f) })
            // Rotated by +90°, (x, y) moves to (height - 1 - y, x): the square is at 400..449 × 500..549 shown.
            editor.preview.restoreCrop(RectF(380f, 480f, 470f, 570f))
            val crop = editor.createCrop()
            try {
                assertEquals(180 to 180, crop.width to crop.height)
                assertEquals(1, original.regions.size)
                fun dark(x: Int, y: Int) = Color.red(crop.getPixel(x, y)) < 40
                assertTrue(dark(40, 40) && dark(139, 139) && dark(90, 90))
                assertTrue(!dark(39, 39) && !dark(140, 140) && !dark(1, 1))
            } finally { crop.recycle() }
        } finally { editor.dispose(); shown.recycle(); full.recycle() }
    }

    @Test fun flipsAfterSamplingShiftTheOrigin() {
        val open = { null as java.io.InputStream? }
        // 4001 × 3000 stored; decoded with sample 2 to 2001 × 1500 before turning upright.
        for ((orientation, expected) in listOf(1 to (0 to 0), 3 to (-1 to 0), 6 to (0 to 0), 8 to (0 to -1))) {
            val swapped = orientation in 5..8
            val pixels = requireNotNull(RegionOriginalPixels.sampledThenOriented(open, 4001, 3000, orientation, 2,
                if (swapped) 1500 else 2001, if (swapped) 2001 else 1500))
            assertEquals("EXIF $orientation", expected, pixels.originX to pixels.originY)
        }
        assertNull(RegionOriginalPixels.sampledThenOriented(open, 2000, 1500, 1, 1, 2000, 1500))
        // A shown size that is not the stored size reduced by the sample has no known mapping.
        assertNull(RegionOriginalPixels.sampledThenOriented(open, 4001, 3000, 1, 2, 1000, 750))
    }

    @Test fun storedRegionsAreReadUprightForEveryOrientation() {
        val stored = coded(331, 257)
        val bytes = java.io.ByteArrayOutputStream().also { stored.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        try {
            for (orientation in 1..8) {
                val spec = imageOrientationTransform(orientation)
                val upright = Bitmap.createBitmap(stored, 0, 0, stored.width, stored.height,
                    Matrix().apply { setRotate(spec.rotationDegrees); postScale(spec.scaleX, spec.scaleY) }, false)
                val original = RegionOriginalPixels({ bytes.inputStream() }, stored.width, stored.height, orientation, 2)
                assertEquals(upright.width to upright.height, original.width to original.height)
                val region = Rect(17, 23, 101, 140)
                val actual = requireNotNull(original.decode(region))
                try {
                    assertArrayEquals("EXIF $orientation",
                        pixels(Bitmap.createBitmap(upright, region.left, region.top, region.width(), region.height())), pixels(actual))
                } finally { actual.recycle(); if (upright !== stored) upright.recycle() }
                assertNull(original.decode(Rect(0, 0, original.width + 1, 10)))
            }
        } finally { stored.recycle() }
    }

    @Test fun importsReducedForTheEditorOfferTheOriginalPixels() {
        val file = java.io.File.createTempFile("qrevy-original-", ".png")
        val source = coded(2700, 900)
        var shown: Bitmap? = null
        var original: OriginalPixels? = null
        try {
            file.outputStream().use { assertTrue(source.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val controller = ImageImportController(RuntimeEnvironment.getApplication().contentResolver,
                java.util.concurrent.Executor { it.run() }, { it() }, { 1 }, { false }, {}, { throw AssertionError(it) })
            controller.load(1, android.net.Uri.fromFile(file), null) { bitmap, pixels -> shown = bitmap; original = pixels }
            assertEquals(1350 to 450, requireNotNull(shown).width to shown!!.height)
            val pixels = requireNotNull(original)
            assertEquals(Triple(2, 2700, 900), Triple(pixels.sample, pixels.width, pixels.height))
            val crop = requireNotNull(pixels.decode(Rect(2500, 700, 2700, 900)))
            try {
                assertArrayEquals(pixels(Bitmap.createBitmap(source, 2500, 700, 200, 200)), pixels(crop))
            } finally { crop.recycle() }
        } finally { shown?.recycle(); source.recycle(); file.delete() }
    }

    @Test fun importsWithinTheBoundHaveNoSeparateOriginal() {
        val file = java.io.File.createTempFile("qrevy-original-", ".png")
        val source = coded(1200, 900)
        var shown: Bitmap? = null
        var delivered = false
        var original: OriginalPixels? = null
        try {
            file.outputStream().use { assertTrue(source.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val controller = ImageImportController(RuntimeEnvironment.getApplication().contentResolver,
                java.util.concurrent.Executor { it.run() }, { it() }, { 1 }, { false }, {}, { throw AssertionError(it) })
            controller.load(1, android.net.Uri.fromFile(file), null) { bitmap, pixels -> shown = bitmap; original = pixels; delivered = true }
            assertTrue(delivered)
            assertNull(original)
        } finally { shown?.recycle(); source.recycle(); file.delete() }
    }
}
