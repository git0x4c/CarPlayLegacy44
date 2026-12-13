package com.shilapi.xcertplay.legacy

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import com.shilapi.xcertplay.CarPlayBackgroundSession
import com.shilapi.xcertplay.CarPlayHostActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * Smoke test for the Legacy home: it must inflate and survive a resume/pause cycle. This cannot
 * prove a 4.4 head unit, but it catches a broken theme, view or lifecycle before a car test does.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class LegacyHomeActivityTest {
    @Test
    fun homeBuildsAndShowsReadiness() {
        CarPlayBackgroundSession.clear()
        val controller = Robolectric.buildActivity(LegacyHomeActivity::class.java).setup()
        val activity = controller.get()
        val content = activity.findViewById<View>(android.R.id.content)
        assertNotNull(content)
        val scroll = (content as ViewGroup).getChildAt(0) as ScrollView
        val root = scroll.getChildAt(0) as ViewGroup
        val texts = collectTexts(root)
        assertTrue("home must show a self-check line: $texts", texts.any { it.startsWith("自检：") })
        controller.pause().stop().destroy()
    }

    @Test
    fun clickingOpenCarPlayWhileConnectedBringsProjectionToFront() {
        CarPlayBackgroundSession.clear()
        // Simulate an active background session via reflection on CarPlayBackgroundSession.stopAction
        val stopField = CarPlayBackgroundSession::class.java.getDeclaredField("stopAction")
        stopField.isAccessible = true
        val dummyStop: (() -> Unit) -> Unit = { done -> done() }
        stopField.set(CarPlayBackgroundSession, dummyStop)
        CarPlayBackgroundSession.active = true
        try {
            val controller = Robolectric.buildActivity(LegacyHomeActivity::class.java).setup()
            val activity = controller.get()
            val root = ((activity.findViewById<View>(android.R.id.content) as ViewGroup)
                .getChildAt(0) as ScrollView).getChildAt(0) as ViewGroup
            val openButton = findButton(root, "打开 CarPlay")
            assertNotNull("connected home must show '打开 CarPlay' button", openButton)
            assertTrue("open CarPlay button must stay enabled when connected", openButton!!.isEnabled)
            openButton.performClick()

            val next = Shadows.shadowOf(activity).nextStartedActivity
            assertNotNull("clicking '打开 CarPlay' must launch CarPlayHostActivity", next)
            assertEquals(CarPlayHostActivity::class.java.name, next.component?.className)
            assertTrue(
                "reopening projection must reorder existing task to front",
                (next.flags and Intent.FLAG_ACTIVITY_REORDER_TO_FRONT) != 0,
            )
            controller.pause().stop().destroy()
        } finally {
            CarPlayBackgroundSession.clear()
        }
    }

    @Test
    @Config(sdk = [29], qualifiers = "w800dp-h480dp-mdpi")
    fun homeRendersCompactLandscapeAndEnableAllAutomationPresetWorks() {
        CarPlayBackgroundSession.clear()
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        com.shilapi.xcertplay.DiPlayPreferences.saveAutoConnect(app, false)
        com.shilapi.xcertplay.DiPlayPreferences.saveAutoStartHotspot(app, false)
        com.shilapi.xcertplay.AirPlayPersistence.saveAutoStartOnBoot(app, false)
        com.shilapi.xcertplay.AirPlayPersistence.saveSilentBackgroundConnect(app, true)

        val controller = Robolectric.buildActivity(LegacyHomeActivity::class.java).setup()
        val activity = controller.get()
        val root = ((activity.findViewById<View>(android.R.id.content) as ViewGroup)
            .getChildAt(0) as ScrollView).getChildAt(0) as ViewGroup
        val texts = collectTexts(root)
        assertTrue("compact landscape must show readiness: $texts", texts.any { it.startsWith("自检：") })
        assertTrue("compact landscape must show quick controls: $texts", texts.any { it == "驾车快捷控制" })

        val enableAll = findButton(root, "一键全开")
        assertNotNull("home must expose '一键全开' preset button", enableAll)
        enableAll!!.performClick()

        assertTrue(com.shilapi.xcertplay.DiPlayPreferences.autoConnect(app))
        assertTrue(com.shilapi.xcertplay.DiPlayPreferences.autoStartHotspot(app))
        assertTrue(com.shilapi.xcertplay.AirPlayPersistence.loadAutoStartOnBoot(app))
        org.junit.Assert.assertFalse(
            "一键全开 must keep silent background connect off so boot visibly launches the app",
            com.shilapi.xcertplay.AirPlayPersistence.loadSilentBackgroundConnect(app),
        )
        controller.pause().stop().destroy()
    }

    @Test
    @Config(sdk = [29], qualifiers = "zh-rCN")
    fun appNameResolvesToCarPlayLegacy44InSimplifiedChinese() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        assertEquals("CarPlayLegacy44", app.getString(com.shilapi.xcertplay.host.R.string.app_name))
    }

    @Test
    @Config(sdk = [29], qualifiers = "en")
    fun appNameResolvesToCarPlayLegacy44InDefaultLocale() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        assertEquals("CarPlayLegacy44", app.getString(com.shilapi.xcertplay.host.R.string.app_name))
    }

    private fun collectTexts(group: ViewGroup): List<String> {
        val out = mutableListOf<String>()
        for (index in 0 until group.childCount) {
            when (val child = group.getChildAt(index)) {
                is TextView -> out += child.text?.toString().orEmpty()
                is ViewGroup -> out += collectTexts(child)
            }
        }
        return out
    }

    private fun findButton(group: ViewGroup, label: String): Button? {
        for (index in 0 until group.childCount) {
            when (val child = group.getChildAt(index)) {
                is Button -> if (child.text?.toString() == label) return child
                is ViewGroup -> findButton(child, label)?.let { return it }
            }
        }
        return null
    }
}
