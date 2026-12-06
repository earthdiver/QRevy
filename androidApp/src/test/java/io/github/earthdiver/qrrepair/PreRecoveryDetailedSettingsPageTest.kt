package io.github.earthdiver.qrrepair

import android.app.Activity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.ScrollView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PreRecoveryDetailedSettingsPageTest {
    @Test
    @Config(qualifiers = "ja-rJP-w320dp-h640dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun fixedCandidateOptionWrapsAtLargeTextSize() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        try {
            @Suppress("DEPRECATION")
            activity.resources.updateConfiguration(android.content.res.Configuration(activity.resources.configuration).apply {
                fontScale = 1.5f
            }, activity.resources.displayMetrics)
            val option = CheckBox(activity).apply { setText(R.string.allow_fixed_corrections) }
            option.measure(View.MeasureSpec.makeMeasureSpec(296, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            option.layout(0, 0, option.measuredWidth, option.measuredHeight)
            val layout = requireNotNull(option.layout)
            org.junit.Assert.assertTrue(layout.lineCount > 1)
            for (line in 0 until layout.lineCount) {
                assertEquals(0, layout.getEllipsisCount(line))
                org.junit.Assert.assertTrue(layout.getLineWidth(line) <= option.width - option.compoundPaddingLeft - option.compoundPaddingRight)
            }
            org.junit.Assert.assertTrue(layout.height <= option.height - option.compoundPaddingTop - option.compoundPaddingBottom)
        } finally { controller.pause().stop().destroy() }
    }

    @Test
    fun exportButtonsFollowErrorLimitsAndTextMatrixExportIsLast() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val formatLimitControl = View(activity)
        val dataEccLimitControl = View(activity)
        val partialBitControl = View(activity)
        val priorityControl = View(activity)
        val utf8 = CheckBox(activity)
        val singleSegment = CheckBox(activity)
        var textExports = 0
        var angleEntries = 0
        val page = PreRecoveryDetailedSettingsPage(
            context = activity,
            buttonFactory = { label, action -> Button(activity).apply {
                text = label
                setOnClickListener { action() }
            } },
            scrollRow = { views -> LinearLayout(activity).apply { views.forEach(::addView) } },
            polarity = RadioGroup(activity),
            searchQuadNeighborhood = CheckBox(activity),
            assumeUtf8ByteSegments = utf8,
            trustKnownPayloadCount = singleSegment,
            allowFixedCorrections = CheckBox(activity),
            formatMismatchLimitControl = formatLimitControl,
            dataEccMismatchLimitControl = dataEccLimitControl,
            actions = DetailedSettingsPageActions(rotateBy = {}, enterRotation = { angleEntries++ }, resetRotation = {},
                saveDiagnosticInput = {}, saveTextMatrix = { textExports++ }),
            partialBitSearchControl = partialBitControl,
            prioritySearchControl = priorityControl,
        )

        val content = (page.view as ScrollView).getChildAt(0) as LinearLayout

        assertEquals(content.indexOfChild(partialBitControl) + 1, content.indexOfChild(priorityControl))
        assertEquals(content.indexOfChild(utf8) + 2, content.indexOfChild(singleSegment))
        assertSame(formatLimitControl, content.getChildAt(content.childCount - 4))
        assertSame(dataEccLimitControl, content.getChildAt(content.childCount - 3))
        assertEquals(
            activity.getString(R.string.save_debug_input),
            (content.getChildAt(content.childCount - 2) as Button).text,
        )
        val export = content.getChildAt(content.childCount - 1) as Button
        assertEquals(activity.getString(R.string.save_pre_recovery_text_matrix), export.text)
        export.performClick()
        assertEquals(1, textExports)

        // Angle entry follows Right 90° and precedes Reset rotation.
        val rotation = (content.getChildAt(1) as LinearLayout).let { row -> (0 until row.childCount).map { row.getChildAt(it) as Button } }
        val labels = rotation.map { it.text.toString() }
        val entry = labels.indexOf(activity.getString(R.string.rotate_enter_angle))
        assertEquals(labels.indexOf(activity.getString(R.string.rotate_right_90)) + 1, entry)
        assertEquals(activity.getString(R.string.reset_rotation), labels[entry + 1])
        rotation[entry].performClick()
        assertEquals(1, angleEntries)
    }
}
