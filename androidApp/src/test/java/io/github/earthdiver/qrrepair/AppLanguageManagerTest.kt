package io.github.earthdiver.qrrepair

import android.app.Activity
import android.app.AlertDialog
import android.content.res.Configuration
import java.util.Locale
import android.os.Looper
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
class AppLanguageManagerTest {
    @Test
    @Config(sdk = [35], qualifiers = "ja-rJP")
    fun JapaneseSystemDefaultsToJapanese() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        clearPreference(activity)
        assertEquals(AppLanguage.JAPANESE, AppLanguageManager.selected(activity))
        val wrapped = AppLanguageManager.wrap(activity)
        assertEquals("メニュー", wrapped.getString(R.string.menu))
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-rUS")
    fun nonJapaneseSystemDefaultsToEnglishAndSavedChoiceWins() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        clearPreference(activity)
        assertEquals(AppLanguage.ENGLISH, AppLanguageManager.selected(activity))
        assertEquals("Menu", AppLanguageManager.wrap(activity).getString(R.string.menu))
        AppLanguageManager.save(activity, AppLanguage.JAPANESE)
        assertEquals(AppLanguage.JAPANESE, AppLanguageManager.selected(activity))
        assertEquals("メニュー", AppLanguageManager.wrap(activity).getString(R.string.menu))
    }

    @Test
    @Config(sdk = [35], qualifiers = "ja-rJP")
    fun switchingLanguageKeepsInMemoryWorkAndDisplayedPayload() {
        clearPreference(org.robolectric.RuntimeEnvironment.getApplication())
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(Looper.getMainLooper()).idle()
        (ShadowDialog.getLatestDialog() as? AlertDialog)?.dismiss()
        val prepared = io.github.earthdiver.qrrepair.ui.BitmapUtils.prepare(
            android.graphics.Bitmap.createBitmap(32, 32, android.graphics.Bitmap.Config.ARGB_8888),
        )
        MainActivity::class.java.getDeclaredField("prepared").apply {
            isAccessible = true
            set(activity, prepared)
        }
        val contentField = MainActivity::class.java.getDeclaredField("contentPreviewText").apply { isAccessible = true }
        (contentField.get(activity) as TextView).text = "復号内容: 日本語"

        MainActivity::class.java.getDeclaredMethod("applyLanguage", AppLanguage::class.java).apply {
            isAccessible = true
            invoke(activity, AppLanguage.ENGLISH)
        }

        assertSame(prepared, MainActivity::class.java.getDeclaredField("prepared").apply { isAccessible = true }.get(activity))
        assertEquals("復号内容: 日本語", (contentField.get(activity) as TextView).text.toString())
        assertNotNull(findText(activity.window.decorView, "Menu"))
        clearPreference(activity)
    }

    @Test
    @Config(sdk = [35], qualifiers = "ja-rJP")
    fun classicInitialTextFollowsLanguageChangesInBothDirections() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        AppStylePreferences.save(app, AppStyle.CLASSIC)
        AppLanguageManager.save(app, AppLanguage.JAPANESE)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            shadowOf(Looper.getMainLooper()).idle()
            (ShadowDialog.getLatestDialog() as? AlertDialog)?.dismiss()
            val changeLanguage = MainActivity::class.java.getDeclaredMethod("applyLanguage", AppLanguage::class.java)
                .apply { isAccessible = true }
            for (language in listOf(AppLanguage.ENGLISH, AppLanguage.JAPANESE)) {
                changeLanguage.invoke(activity, language)
                for (resource in listOf(R.string.menu, R.string.select_image_prompt,
                    R.string.initial_guide, R.string.no_content_preview)) {
                    val expected = activity.getString(resource)
                    assertNotNull("Missing localized text: $expected", findText(activity.window.decorView, expected))
                }
            }
        } finally {
            controller.pause().stop().destroy()
            clearPreference(app)
            app.getSharedPreferences("app_appearance", Activity.MODE_PRIVATE).edit().clear().commit()
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "ja-rJP")
    fun classicImmediateResultRelocalizesLabelsAndPreservesPayload() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        AppStylePreferences.save(app, AppStyle.CLASSIC)
        AppLanguageManager.save(app, AppLanguage.JAPANESE)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            shadowOf(Looper.getMainLooper()).idle()
            (ShadowDialog.getLatestDialog() as? AlertDialog)?.dismiss()
            val payload = "日本語の内容\nhttps://example.test/?value=秘密"
            val result = com.google.zxing.Result(payload, byteArrayOf(1, 2, 3),
                emptyArray(), com.google.zxing.BarcodeFormat.QR_CODE)
            MainActivity::class.java.getDeclaredMethod("showImmediateQrResult", com.google.zxing.Result::class.java)
                .apply { isAccessible = true }.invoke(activity, result)
            val notice = ShadowDialog.getLatestDialog() as AlertDialog
            notice.dismiss()
            val changeLanguage = MainActivity::class.java.getDeclaredMethod("applyLanguage", AppLanguage::class.java)
                .apply { isAccessible = true }
            for (language in listOf(AppLanguage.ENGLISH, AppLanguage.JAPANESE)) {
                changeLanguage.invoke(activity, language)
                val japanese = language == AppLanguage.JAPANESE
                assertNotNull(findText(activity.window.decorView, if (japanese)
                    "正常なQRコードを即時デコードしました。修復は不要です。"
                    else "The valid QR code was decoded immediately; repair is unnecessary."))
                assertNotNull(findText(activity.window.decorView, if (japanese)
                    "案内: 内容を確認してください。必要な場合のみ『修復する』を開けます。"
                    else "Guide: Review the content. Open Repair only if needed."))
                assertNotNull(findText(activity.window.decorView,
                    (if (japanese) "内容プレビュー: 正常QR\n" else "Content preview: Valid QR\n") + payload))
                assertSame(notice, ShadowDialog.getLatestDialog())
            }
        } finally {
            controller.pause().stop().destroy()
            clearPreference(app)
            app.getSharedPreferences("app_appearance", Activity.MODE_PRIVATE).edit().clear().commit()
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-rUS")
    @Suppress("DEPRECATION")
    fun activityResourcesAndDynamicTextFollowTheSavedLanguageAfterResourceDrift() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        clearPreference(app)
        AppLanguageManager.save(app, AppLanguage.JAPANESE)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        try {
            for (language in listOf(AppLanguage.JAPANESE, AppLanguage.ENGLISH, AppLanguage.JAPANESE)) {
                AppLanguageManager.applyTo(activity, language)
                val rawResources = activity.baseContext.resources
                rawResources.updateConfiguration(Configuration(rawResources.configuration).apply {
                    setLocale(if (language == AppLanguage.JAPANESE) Locale.ENGLISH else Locale.JAPANESE)
                }, rawResources.displayMetrics)
                assertEquals(language, AppLanguageManager.selected(activity))
                assertEquals(if (language == AppLanguage.JAPANESE) "メニュー" else "Menu",
                    activity.getString(R.string.menu))
                assertEquals(language.tag, activity.resources.configuration.locales[0].language)
                assertEquals(if (language == AppLanguage.JAPANESE) "日本語" else "English",
                    localizedText("日本語", "English"))
                val ui = MainActivity::class.java.getDeclaredMethod("ui", String::class.java, String::class.java)
                    .apply { isAccessible = true }
                assertEquals(localizedText("日本語", "English"), ui.invoke(activity, "日本語", "English"))
            }
        } finally {
            controller.pause().stop().destroy()
            clearPreference(app)
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-rUS")
    @Suppress("DEPRECATION")
    fun cameraResourcesFollowTheSameAppLanguageAfterResourceDrift() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        clearPreference(app)
        AppLanguageManager.save(app, AppLanguage.JAPANESE)
        val controller = Robolectric.buildActivity(CameraActivity::class.java).setup()
        val activity = controller.get()
        try {
            val rawResources = activity.baseContext.resources
            rawResources.updateConfiguration(Configuration(rawResources.configuration).apply {
                setLocale(Locale.ENGLISH)
            }, rawResources.displayMetrics)
            assertEquals("メニュー", activity.getString(R.string.menu))
            assertEquals(AppLanguage.JAPANESE, AppLanguageManager.current)
        } finally {
            controller.pause().stop().destroy()
            clearPreference(app)
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-rUS")
    fun newLaunchWithoutASavedChoiceUsesTheSystemLanguageForAllText() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        clearPreference(app)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            assertEquals(AppLanguage.ENGLISH, AppLanguageManager.current)
            assertEquals("Menu", controller.get().getString(R.string.menu))
            assertNotNull(findText(controller.get().window.decorView, "Menu"))
            assertEquals("English", localizedText("日本語", "English"))
        } finally {
            controller.pause().stop().destroy()
            clearPreference(app)
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-rUS")
    fun savedLanguageSurvivesActivityRecreationAndANewLaunch() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        clearPreference(app)
        try {
            for (language in AppLanguage.entries) {
                AppLanguageManager.save(app, language)
                val menu = if (language == AppLanguage.JAPANESE) "メニュー" else "Menu"
                val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
                try {
                    assertNotNull(findText(controller.get().window.decorView, menu))
                    controller.recreate()
                    assertNotNull(findText(controller.get().window.decorView, menu))
                    assertEquals(language, AppLanguageManager.current)
                } finally { controller.pause().stop().destroy() }
                val reopened = Robolectric.buildActivity(MainActivity::class.java).setup()
                try {
                    assertNotNull(findText(reopened.get().window.decorView, menu))
                    assertEquals(language, AppLanguageManager.current)
                } finally { reopened.pause().stop().destroy() }
            }
        } finally { clearPreference(app) }
    }

    private fun findText(view: android.view.View, expected: String): TextView? {
        if (view is TextView && view.text.toString() == expected) return view
        if (view is android.view.ViewGroup) {
            for (index in 0 until view.childCount) findText(view.getChildAt(index), expected)?.let { return it }
        }
        return null
    }

    private fun clearPreference(context: android.content.Context) {
        context.getSharedPreferences("app_language", Activity.MODE_PRIVATE).edit().clear().commit()
    }
}
