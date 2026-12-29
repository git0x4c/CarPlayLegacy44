package com.shilapi.xcertplay.legacy

import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import com.shilapi.xcertplay.AirPlayPersistence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The Dalvik-era smoke test: CarPlayLegacy44 must inflate and survive its lifecycle on the Android
 * 4.4 (API 19) framework, where `values/` resources win (Theme.Holo, no Theme.Material) and every
 * API used by the screens has to exist on the device.
 *
 * Run it with Robolectric 4.12.2 (4.13+ dropped API 19):
 * `./gradlew :common:testDebugUnitTest -Pdiplay.api19Smoke=true`
 *
 * It is a JVM test under the real 4.4 framework classes, not Dalvik: it cannot prove dexopt, the
 * GPU, Bluetooth or the head unit's own hotspot firmware. Those still need the car test.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [19], qualifiers = "w1280dp-h720dp-mdpi")
class LegacyApi19SmokeTest {
    @Test
    fun theTestReallyRunsOnTheApi19Framework() {
        assertEquals(19, Build.VERSION.SDK_INT)
    }

    @Test
    fun homeInflatesOnApi19() {
        val controller = Robolectric.buildActivity(LegacyHomeActivity::class.java).setup()
        val activity = controller.get()
        val content = activity.findViewById<View>(android.R.id.content)
        assertNotNull(content)
        val scroll = (content as ViewGroup).getChildAt(0) as ScrollView
        val root = scroll.getChildAt(0) as ViewGroup
        val texts = collectTexts(root)
        assertTrue("home must show a self-check line on API 19: $texts", texts.any { it.startsWith("自检：") })
        assertTrue("home must show the connect action on API 19: $texts", texts.any { it == "连接 CarPlay" })
        assertTrue("home must show the automatic-connect switch on API 19: $texts", texts.any { it == "打开 CarPlayLegacy44 时连接" })
        controller.pause().stop().destroy()
    }

    @Test
    fun settingsInflateOnApi19() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        AirPlayPersistence.saveMediaBufferMillis(app, 500)
        val controller = Robolectric.buildActivity(LegacySettingsActivity::class.java).setup()
        val activity = controller.get()
        val content = activity.findViewById<View>(android.R.id.content) as ViewGroup
        val root = (content.getChildAt(0) as ScrollView).getChildAt(0) as ViewGroup
        val texts = collectTexts(root)
        assertTrue("settings must list the display scale on API 19: $texts", texts.any { it == "分辨率" })
        assertTrue("settings must list the bluetooth audio toggle on API 19: $texts", texts.any { it == "声音走车机蓝牙（仅画面与触控）" })
        assertTrue("settings must list the audio buffer on API 19: $texts", texts.any { it == "音乐缓冲" })
        assertTrue("settings must show the product name on API 19: $texts", texts.any { it == "CarPlayLegacy44" })
        assertTrue("settings must show open-source licenses button on API 19: $texts", texts.any { it == "开源许可证与法律声明" })
        assertTrue("settings must show night mode policy on API 19: $texts", texts.any { it == "日夜模式" })
        assertTrue("settings must expose LAN phone companion on API 19: $texts", texts.any { it.contains("手机扫码助手") })
        assertTrue("settings must expose offline static-IP guide on API 19: $texts", texts.any { it.contains("手机保网向导") })
        assertTrue("settings must expose steering key learning on API 19: $texts", texts.any { it.contains("方向盘按键学习") })
        assertTrue("settings must expose offline help manual on API 19: $texts", texts.any { it.contains("离线帮助与排障手册") })
        controller.pause().stop().destroy()
    }

    @Test
    @Config(sdk = [19], qualifiers = "w800dp-h480dp-mdpi")
    fun homeAndSettingsInflateOnApi19Compact800x480() {
        val homeController = Robolectric.buildActivity(LegacyHomeActivity::class.java).setup()
        val homeRoot = ((homeController.get().findViewById<View>(android.R.id.content) as ViewGroup)
            .getChildAt(0) as ScrollView).getChildAt(0) as ViewGroup
        val homeTexts = collectTexts(homeRoot)
        assertTrue("800x480 API 19 home must show self-check: $homeTexts", homeTexts.any { it.startsWith("自检：") })
        assertTrue("800x480 API 19 home must show connect button: $homeTexts", homeTexts.any { it == "连接 CarPlay" })
        homeController.pause().stop().destroy()

        val settingsController = Robolectric.buildActivity(LegacySettingsActivity::class.java).setup()
        val settingsRoot = ((settingsController.get().findViewById<View>(android.R.id.content) as ViewGroup)
            .getChildAt(0) as ScrollView).getChildAt(0) as ViewGroup
        val settingsTexts = collectTexts(settingsRoot)
        assertTrue("800x480 API 19 settings must show scale: $settingsTexts", settingsTexts.any { it == "分辨率" })
        settingsController.pause().stop().destroy()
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
}
