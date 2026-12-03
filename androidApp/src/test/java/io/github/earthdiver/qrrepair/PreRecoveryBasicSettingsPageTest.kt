package io.github.earthdiver.qrrepair

import android.app.Activity
import android.util.TypedValue
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PreRecoveryBasicSettingsPageTest {
    @Test
    fun formatControlsAreTheLastItemInsideTheScrollableContent() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val footer = View(activity)
        val page = createPage(activity, footer = footer)

        val scroll = page.view as ScrollView
        val content = scroll.getChildAt(0) as LinearLayout
        val summary = (0 until content.childCount)
            .map(content::getChildAt)
            .filterIsInstance<TextView>()
            .first { it.text == activity.getString(R.string.fixed_geometry_summary) }
        assertSame(footer, content.getChildAt(content.childCount - 1))
        val expectedTextSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            12f,
            activity.resources.displayMetrics,
        )
        assertEquals(expectedTextSize, summary.textSize, 0.01f)
    }

    @Test
    fun unmeasuredRoleClearButtonIsBetweenTheFinderLabelAndPlacementButtons() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val clear = Button(activity).apply { visibility = View.GONE }
        val content = (createPage(activity, clearVisibleFinder = clear).view as ScrollView)
            .getChildAt(0) as LinearLayout
        val index = content.indexOfChild(clear)
        val label = content.getChildAt(index - 1) as TextView
        val placements = content.getChildAt(index + 1) as LinearLayout
        assertEquals(activity.getString(R.string.finder_manual), label.text)
        assertEquals(
            listOf(R.string.top_left, R.string.top_right, R.string.bottom_left, R.string.clear)
                .map(activity::getString),
            (0 until placements.childCount).map { (placements.getChildAt(it) as Button).text.toString() },
        )
        assertEquals(View.GONE, clear.visibility)
        clear.visibility = View.VISIBLE
        assertSame(clear, content.getChildAt(index))
        assertSame(placements, content.getChildAt(index + 1))
    }

    private fun createPage(activity: Activity, footer: View? = null, clearVisibleFinder: View? = null) =
        PreRecoveryBasicSettingsPage(
            context = activity,
            buttonFactory = { label, action -> Button(activity).apply {
                text = label
                setOnClickListener { action() }
            } },
            compactRow = { views -> LinearLayout(activity).apply { views.forEach { addView(it) } } },
            versionButton = Button(activity),
            blackLabel = TextView(activity),
            blackSeekBar = SeekBar(activity),
            enterBlackValue = {},
            whiteLabel = TextView(activity),
            whiteSeekBar = SeekBar(activity),
            enterWhiteValue = {},
            useUnknownColors = CheckBox(activity),
            scrollContentFooter = footer,
            clearVisibleFinder = clearVisibleFinder,
            actions = BasicSettingsPageActions({}, {}, { _, _, _ -> true }, {}, {}, { false }),
        )
}
