package io.github.earthdiver.qrrepair.ui

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import io.github.earthdiver.qrrepair.R
import io.github.earthdiver.qrrepair.core.LumaImage
import io.github.earthdiver.qrrepair.core.RecoveryCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.Executor

/** The crop frame follows a detected symbol until the user takes over; the analysis basis never moves. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AutomaticCropFrameTest {
    private val activity get() = Robolectric.buildActivity(Activity::class.java).setup().get().apply { setTheme(R.style.AppTheme) }

    private class QueuedExecutor : Executor {
        val tasks = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) { tasks += command }
        fun runNext() = tasks.removeFirst().run()
    }

    private class Detection(val frame: DoubleArray?) {
        val stops = mutableListOf<RecoveryCancellation>()
        val sizes = mutableListOf<Pair<Int, Int>>()
        fun detect(bitmap: Bitmap, image: LumaImage, stop: RecoveryCancellation): DoubleArray? {
            stops += stop
            sizes += image.width to image.height
            assertFalse(bitmap.isRecycled)
            return frame
        }
    }

    private fun blank(width: Int = 200, height: Int = 100) =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun buttons(view: View): List<Button> = when (view) {
        is Button -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { buttons(view.getChildAt(it)) }
        else -> emptyList()
    }

    @Test fun detectedFrameMovesTheSelectionButNotTheAnalysisBasis() {
        val executor = QueuedExecutor()
        val detection = Detection(doubleArrayOf(.25, .2, .75, .8))
        val editor = ImageAdjustmentEditor(activity, blank(), onCancel = {}, onApply = {},
            automaticFrame = detection::detect, automaticFrameExecutor = executor)
        val basis = editor.preview.initialCropRect()
        assertEquals(RectF(0f, 0f, 200f, 100f), editor.preview.cropRect())
        executor.runNext()
        idle()
        assertEquals(RectF(50f, 20f, 150f, 80f), editor.preview.cropRect())
        assertEquals(basis, editor.preview.initialCropRect())
        assertEquals(RectF(50f, 20f, 150f, 80f), editor.detectedFrameRect())
        val restore = buttons(editor).single { it.text == activity.getString(R.string.crop_detected_frame) }
        editor.preview.showCrop(RectF(0f, 0f, 200f, 100f))
        restore.performClick()
        assertEquals(RectF(50f, 20f, 150f, 80f), editor.preview.cropRect())
        editor.dispose()
    }

    @Test fun fractionalFramesSnapOutwardToWholePixels() {
        val executor = QueuedExecutor()
        val editor = ImageAdjustmentEditor(activity, blank(), onCancel = {}, onApply = {},
            automaticFrame = Detection(doubleArrayOf(.2501, .0049, .7499, .9999))::detect, automaticFrameExecutor = executor)
        executor.runNext()
        idle()
        assertEquals(RectF(50f, 0f, 150f, 100f), editor.preview.cropRect())
        editor.dispose()
    }

    @Test fun aManualChangeBeforeTheResultKeepsTheSelectionAndStopsDetection() {
        val executor = QueuedExecutor()
        val detection = Detection(doubleArrayOf(.25, .2, .75, .8))
        val editor = ImageAdjustmentEditor(activity, blank(), onCancel = {}, onApply = {},
            automaticFrame = detection::detect, automaticFrameExecutor = executor)
        requireNotNull(editor.preview.onUserCrop).invoke()
        executor.runNext()
        idle()
        assertTrue(detection.stops.isEmpty() || detection.stops.single().isCancelled())
        assertEquals(RectF(0f, 0f, 200f, 100f), editor.preview.cropRect())
        assertNull(editor.detectedFrameRect())
        editor.dispose()
    }

    @Test fun rotationDiscardsTheEarlierResultAndDetectsOnTheRotatedImage() {
        val executor = QueuedExecutor()
        val detection = Detection(doubleArrayOf(.1, .1, .5, .5))
        val editor = ImageAdjustmentEditor(activity, blank(), onCancel = {}, onApply = {},
            automaticFrame = detection::detect, automaticFrameExecutor = executor)
        editor.restoreState(Bundle().apply { putFloat("rotation", 90f); putBoolean("manualCrop", false) })
        assertEquals(2, executor.tasks.size)
        executor.runNext()
        idle()
        assertNull(editor.detectedFrameRect())
        executor.runNext()
        idle()
        assertEquals(100 to 200, detection.sizes.last())
        assertEquals(RectF(10f, 20f, 50f, 100f), editor.preview.cropRect())
        editor.dispose()
    }

    @Test fun aRestoredManualSelectionIsNotReplaced() {
        val executor = QueuedExecutor()
        val detection = Detection(doubleArrayOf(.1, .1, .5, .5))
        val editor = ImageAdjustmentEditor(activity, blank(), onCancel = {}, onApply = {},
            automaticFrame = detection::detect, automaticFrameExecutor = executor)
        editor.restoreState(Bundle().apply { putFloatArray("crop", floatArrayOf(5f, 5f, 60f, 60f)) })
        while (executor.tasks.isNotEmpty()) executor.runNext()
        idle()
        assertEquals(RectF(5f, 5f, 60f, 60f), editor.preview.cropRect())
        assertNull(editor.detectedFrameRect())
        editor.dispose()
    }

    @Test fun applyingAndDisposalStopDetection() {
        for (dispose in listOf(false, true)) {
            val executor = QueuedExecutor()
            val detection = Detection(doubleArrayOf(.25, .2, .75, .8))
            var applied = false
            val editor = ImageAdjustmentEditor(activity, blank(), onCancel = {}, onApply = { applied = true },
                automaticFrame = detection::detect, automaticFrameExecutor = executor)
            if (dispose) editor.dispose()
            else buttons(editor).single { it.text == activity.getString(R.string.crop_and_analyze) }.performClick()
            assertEquals(!dispose, applied)
            executor.runNext()
            idle()
            // A stopped detection either never starts or sees its stop request.
            assertTrue(detection.stops.all { it.isCancelled() })
            assertNull(editor.detectedFrameRect())
            if (!dispose) assertEquals(RectF(0f, 0f, 200f, 100f), editor.preview.cropRect())
            if (!dispose) editor.dispose()
        }
    }

    @Test fun cropWithoutCroppingNeverStartsDetection() {
        val executor = QueuedExecutor()
        val editor = ImageAdjustmentEditor(activity, blank(), allowCrop = false, onCancel = {}, onApply = {},
            automaticFrame = { _, _, _ -> error("Detection must not run") }, automaticFrameExecutor = executor)
        assertTrue(executor.tasks.isEmpty())
        editor.dispose()
    }
}
