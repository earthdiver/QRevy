package io.github.earthdiver.qrrepair

import android.app.AlertDialog
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS")
class PrivacyLocalizationTest {
    @Test fun privacyBodyFollowsLanguageChangesWithoutRestarting() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        try {
            for (language in listOf(AppLanguage.JAPANESE, AppLanguage.ENGLISH, AppLanguage.JAPANESE)) {
                MainActivity::class.java.getDeclaredMethod("applyLanguage", AppLanguage::class.java)
                    .apply { isAccessible = true }.invoke(activity, language)
                MainActivity::class.java.getDeclaredMethod("showLicensesAndPrivacy")
                    .apply { isAccessible = true }.invoke(activity)
                val dialog = ShadowDialog.getLatestDialog() as AlertDialog
                assertTrue(dialog.isShowing)
                // Inspect the supplied content without depending on a scheduled decor traversal.
                val body = descendants(shadowOf(dialog).view).filterIsInstance<TextView>()
                    .single { it.text.contains("Apache License 2.0") }.text.toString()
                if (language == AppLanguage.JAPANESE) {
                    assertTrue(body.startsWith("プライバシー"))
                    assertTrue(body.contains("自動保存"))
                    assertTrue(body.contains("最大20件"))
                    assertTrue(body.contains("暗号化するものではありません"))
                } else {
                    assertTrue(body.startsWith("Privacy"))
                    assertTrue(body.contains("automatically saves"))
                    assertTrue(body.contains("20 saved sessions"))
                    assertTrue(body.contains("do not encrypt"))
                }
                // The bundled license remains available after the translated privacy notice.
                assertTrue(body.contains("Apache License"))
                dialog.dismiss()
            }
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun noticesHaveFormattedHeadingsAndKeepLicenseBodiesWithoutDevelopmentInstructions() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val resources = controller.get().resources
            val text = licenseText(resources)
            assertTrue(text is android.text.Spanned)
            val styled = text as android.text.Spanned
            assertTrue(styled.getSpans(0, text.length, android.text.style.StyleSpan::class.java).isNotEmpty())
            assertFalse(text.contains("# Third-party notices"))
            assertFalse(text.contains("Release-audit note"))
            assertFalse(text.contains("releaseRuntimeClasspath"))
            assertFalse(text.contains("must be reviewed separately"))
            fun raw(id: Int) = resources.openRawResource(id).bufferedReader().use { it.readText() }
            assertTrue(text.contains(raw(R.raw.apache_2_0)))
            val nativeBodies = raw(R.raw.third_party_notices)
                .substringAfter("## ZXing-C++ bundled conversion code and native runtime notices\n")
            assertTrue(nativeBodies.isNotBlank())
            assertTrue(text.contains(nativeBodies))
            for (notice in listOf("Copyright (C) 2022-2026 gitlost", "Bjoern Hoehrmann", "Copyright 2016-2024 JetBrains")) {
                assertTrue("Missing notice: $notice", text.contains(notice))
            }
        } finally { controller.pause().stop().destroy() }
    }

    private fun descendants(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
}
