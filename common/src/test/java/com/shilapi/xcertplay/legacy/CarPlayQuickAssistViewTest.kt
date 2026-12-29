package com.shilapi.xcertplay.legacy

import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class CarPlayQuickAssistViewTest {
    @Test
    fun expandsTriggersAllActionsAndAutoCollapses() {
        val app = RuntimeEnvironment.getApplication()
        var homeClicks = 0
        var siriClicks = 0
        var nightClicks = 0
        var reconnectClicks = 0
        var reportClicks = 0

        val assist = CarPlayQuickAssistView(
            context = app,
            isZh = true,
            onReturnHome = { homeClicks++ },
            onToggleNightMode = { nightClicks++ },
            onReconnect = { reconnectClicks++ },
            onExportReport = { reportClicks++ },
            onInvokeSiri = { siriClicks++ },
            initialDockRight = false,
            initialTranslationY = 42f,
        )

        assertFalse(assist.isDockedRight())
        assertEquals(42f, assist.translationY, 0.01f)
        assist.showPill(true)
        assertEquals(View.VISIBLE, assist.visibility)
        assertFalse(assist.isExpanded())

        assist.setExpanded(true)
        assertTrue(assist.isExpanded())

        val homeBtn = findByDesc(assist, "quick-assist-home")!!
        homeBtn.performClick()
        assertEquals(1, homeClicks)
        assertFalse("action tap should collapse pill", assist.isExpanded())

        assist.setExpanded(true)
        findByDesc(assist, "quick-assist-siri")!!.performClick()
        assertEquals(1, siriClicks)

        assist.setExpanded(true)
        findByDesc(assist, "quick-assist-night")!!.performClick()
        assertEquals(1, nightClicks)

        assist.setExpanded(true)
        findByDesc(assist, "quick-assist-reconnect")!!.performClick()
        assertEquals(1, reconnectClicks)

        assist.setExpanded(true)
        findByDesc(assist, "quick-assist-report")!!.performClick()
        assertEquals(1, reportClicks)

        assist.showPill(false)
        assertEquals(View.GONE, assist.visibility)
    }

    private fun findByDesc(view: View, desc: String): View? {
        if (view.contentDescription?.toString() == desc) return view
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) {
                findByDesc(view.getChildAt(i), desc)?.let { return it }
            }
        }
        return null
    }
}
