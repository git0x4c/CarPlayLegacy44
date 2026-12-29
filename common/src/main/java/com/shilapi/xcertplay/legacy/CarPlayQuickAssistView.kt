package com.shilapi.xcertplay.legacy

import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/**
 * Unobtrusive edge-docked quick-assist pill shown over the active CarPlay projection screen.
 *
 * Pure native Android Views (API 18/19 safe, zero Compose/Material):
 * - Collapsed: compact translucent edge handle that auto-dims to 30% alpha after 4s idle.
 * - Drag vertically along either screen edge, or across center to dock on the opposite edge,
 *   and persist the chosen dock edge + vertical offset across sessions.
 * - Tap: expands a 5-action pill (Home / Siri / Day-Night / Reconnect / Log) and auto-collapses.
 */
internal class CarPlayQuickAssistView(
    context: Context,
    private val isZh: Boolean,
    private val onReturnHome: () -> Unit,
    private val onToggleNightMode: () -> Unit,
    private val onReconnect: () -> Unit,
    private val onExportReport: () -> Unit,
    private val onInvokeSiri: () -> Unit = {},
    initialDockRight: Boolean = true,
    initialTranslationY: Float = 0f,
    private val onPositionChanged: (Boolean, Float) -> Unit = { _, _ -> },
) : LinearLayout(context) {
    private val handler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val handleView: TextView
    private val actionsContainer: LinearLayout

    private var expanded = false
    private var dockedRight = initialDockRight
    private var downRawX = 0f
    private var downRawY = 0f
    private var startTranslationY = 0f
    private var dragging = false

    private val dimHandleRunnable = Runnable {
        if (!expanded && visibility == View.VISIBLE) {
            animate().alpha(IDLE_ALPHA).setDuration(220L).start()
        }
    }

    private val autoCollapseRunnable = Runnable {
        if (expanded) setExpanded(false)
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        contentDescription = "carplay-quick-assist"
        translationY = initialTranslationY
        setPadding(dp(4), dp(4), dp(4), dp(4))
        background = LegacyUiTheme.rounded(
            radiusPx = dp(22).toFloat(),
            fill = Color.argb(224, 16, 24, 38),
            stroke = Color.argb(128, 104, 168, 255),
            strokeWidthPx = dp(1),
        )

        actionsContainer = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        actionsContainer.addView(
            actionChip(if (isZh) "首页" else "Home", "quick-assist-home") {
                setExpanded(false)
                onReturnHome()
            },
        )
        actionsContainer.addView(
            actionChip("Siri", "quick-assist-siri") {
                setExpanded(false)
                onInvokeSiri()
            },
        )
        actionsContainer.addView(
            actionChip(if (isZh) "日夜" else "Theme", "quick-assist-night") {
                setExpanded(false)
                onToggleNightMode()
            },
        )
        actionsContainer.addView(
            actionChip(if (isZh) "重连" else "Retry", "quick-assist-reconnect") {
                setExpanded(false)
                onReconnect()
            },
        )
        actionsContainer.addView(
            actionChip(if (isZh) "日志" else "Log", "quick-assist-report") {
                setExpanded(false)
                onExportReport()
            },
        )

        handleView = TextView(context).apply {
            text = "≡"
            textSize = 18f
            typeface = LegacyUiTheme.typefaceMedium()
            setTextColor(LegacyUiTheme.TEXT)
            gravity = Gravity.CENTER
            contentDescription = "quick-assist-handle"
            background = LegacyUiTheme.pressableRounded(
                radiusPx = dp(18).toFloat(),
                normalFill = Color.argb(190, 27, 39, 59),
                pressedFill = LegacyUiTheme.ACCENT_SOFT,
            )
        }
        handleView.setOnTouchListener { _, event -> handleDragOrTap(event) }

        rebuildOrder()
        scheduleIdleDim()
    }

    fun isDockedRight(): Boolean = dockedRight

    fun isExpanded(): Boolean = expanded

    fun setExpanded(open: Boolean) {
        expanded = open
        actionsContainer.visibility = if (open) View.VISIBLE else View.GONE
        handleView.text = if (open) "×" else "≡"
        handler.removeCallbacks(dimHandleRunnable)
        handler.removeCallbacks(autoCollapseRunnable)
        animate().cancel()
        alpha = 1f
        if (open) {
            handler.postDelayed(autoCollapseRunnable, AUTO_COLLAPSE_MILLIS)
        } else {
            scheduleIdleDim()
        }
    }

    fun showPill(show: Boolean) {
        if (!show) {
            handler.removeCallbacks(dimHandleRunnable)
            handler.removeCallbacks(autoCollapseRunnable)
            if (expanded) setExpanded(false)
            visibility = View.GONE
            return
        }
        if (visibility != View.VISIBLE) {
            visibility = View.VISIBLE
            alpha = 1f
            scheduleIdleDim()
        }
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(dimHandleRunnable)
        handler.removeCallbacks(autoCollapseRunnable)
        super.onDetachedFromWindow()
    }

    private fun handleDragOrTap(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                handler.removeCallbacks(dimHandleRunnable)
                animate().cancel()
                alpha = 1f
                downRawX = event.rawX
                downRawY = event.rawY
                startTranslationY = translationY
                dragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                    dragging = true
                    if (expanded) setExpanded(false)
                }
                if (dragging) {
                    val parentHeight = (parent as? View)?.height ?: 0
                    val maxOffset = ((parentHeight - height) / 2f - dp(16)).coerceAtLeast(0f)
                    translationY = (startTranslationY + dy).coerceIn(-maxOffset, maxOffset)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!dragging) {
                    setExpanded(!expanded)
                } else {
                    val parentWidth = (parent as? View)?.width ?: 0
                    if (parentWidth > 0) {
                        val shouldDockRight = event.rawX >= parentWidth / 2f
                        if (shouldDockRight != dockedRight) {
                            dockedRight = shouldDockRight
                            updateDockGravity()
                            rebuildOrder()
                        }
                    }
                    onPositionChanged(dockedRight, translationY)
                    scheduleIdleDim()
                }
                dragging = false
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                scheduleIdleDim()
                return true
            }
        }
        return false
    }

    private fun updateDockGravity() {
        val lp = layoutParams as? FrameLayout.LayoutParams ?: return
        lp.gravity = (if (dockedRight) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL
        lp.leftMargin = if (dockedRight) 0 else dp(10)
        lp.rightMargin = if (dockedRight) dp(10) else 0
        layoutParams = lp
    }

    private fun rebuildOrder() {
        removeAllViews()
        val handleLp = LayoutParams(dp(36), dp(36))
        val actionsLp = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        if (dockedRight) {
            addView(actionsContainer, actionsLp)
            addView(handleView, handleLp)
        } else {
            addView(handleView, handleLp)
            addView(actionsContainer, actionsLp)
        }
    }

    private fun actionChip(label: String, desc: String, click: () -> Unit): TextView = TextView(context).apply {
        text = label
        textSize = 13f
        typeface = LegacyUiTheme.typefaceMedium()
        setTextColor(LegacyUiTheme.TEXT)
        gravity = Gravity.CENTER
        contentDescription = desc
        setPadding(dp(11), dp(7), dp(11), dp(7))
        minHeight = dp(36)
        background = LegacyUiTheme.pressableRounded(
            radiusPx = dp(16).toFloat(),
            normalFill = Color.TRANSPARENT,
            pressedFill = LegacyUiTheme.ACCENT_SOFT,
        )
        setOnClickListener { click() }
        layoutParams = LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            dp(36),
        ).apply {
            leftMargin = dp(2)
            rightMargin = dp(2)
        }
    }

    private fun scheduleIdleDim() {
        handler.removeCallbacks(dimHandleRunnable)
        handler.postDelayed(dimHandleRunnable, IDLE_DIM_MILLIS)
    }

    private fun dp(value: Int): Int = LegacyUiTheme.dp(context, value)

    companion object {
        private const val IDLE_ALPHA = 0.30f
        private const val IDLE_DIM_MILLIS = 4_000L
        private const val AUTO_COLLAPSE_MILLIS = 4_500L

        fun createLayoutParams(context: Context, dockRight: Boolean = true): FrameLayout.LayoutParams =
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                (if (dockRight) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL,
            ).apply {
                if (dockRight) rightMargin = LegacyUiTheme.dp(context, 10)
                else leftMargin = LegacyUiTheme.dp(context, 10)
            }
    }
}
