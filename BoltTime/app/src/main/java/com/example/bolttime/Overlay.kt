package com.example.bolttime

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

class ChipSpec(val text: String, val level: Level, val right: Int, val top: Int)

/**
 * Две вещи на экране:
 *  - плашка с подробностями по одному заказу (двигается пальцем, тап скрывает, долгое нажатие = «еду домой»);
 *  - маленькие цветные метки рядом с карточками списка Uklon (не ловят нажатия).
 * Тип TYPE_ACCESSIBILITY_OVERLAY не требует разрешения «Поверх других приложений».
 */
class Hud(private val svc: AccessibilityService, private val onTap: () -> Unit, private val onLong: () -> Unit) {
    private val wm = svc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val dm get() = svc.resources.displayMetrics

    private var panel: LinearLayout? = null
    private var panelLp: WindowManager.LayoutParams? = null
    private var title: TextView? = null
    private var body: TextView? = null

    private var chipLayer: FrameLayout? = null

    private fun dp(v: Float) = (v * dm.density).toInt()

    fun color(l: Level): Int = when (l) {
        Level.GREEN -> Color.argb(240, 27, 130, 62)
        Level.YELLOW -> Color.argb(240, 245, 183, 0)
        Level.RED -> Color.argb(240, 200, 38, 38)
        Level.GREY -> Color.argb(235, 70, 84, 100)
    }

    private fun textColor(l: Level): Int = if (l == Level.YELLOW) Color.rgb(30, 30, 30) else Color.WHITE

    // ---------------- плашка ----------------

    private fun ensurePanel(scale: Float) {
        if (panel != null) return
        val t = TextView(svc).apply {
            setTypeface(typeface, Typeface.BOLD)
        }
        val b = TextView(svc)
        val box = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f * scale), dp(8f * scale), dp(14f * scale), dp(10f * scale))
            addView(t)
            addView(b)
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = Cfg.hudX(svc, dp(8f))
            y = Cfg.hudY(svc, dp(70f))
        }
        attachTouch(box, lp)
        wm.addView(box, lp)
        panel = box
        panelLp = lp
        title = t
        body = b
    }

    private fun attachTouch(v: View, lp: WindowManager.LayoutParams) {
        val slop = ViewConfiguration.get(svc).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        var longFired = false
        val longRunnable = Runnable {
            if (!moved) {
                longFired = true
                onLong()
            }
        }
        v.setOnTouchListener { view, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    startX = lp.x
                    startY = lp.y
                    moved = false
                    longFired = false
                    view.postDelayed(longRunnable, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (!moved && (Math.abs(dx) > slop || Math.abs(dy) > slop)) {
                        moved = true
                        view.removeCallbacks(longRunnable)
                    }
                    if (moved) {
                        // окно прижато к правому верхнему краю: вправо двигаем — отступ уменьшается
                        lp.x = Math.max(0, startX - dx.toInt())
                        lp.y = Math.max(0, startY + dy.toInt())
                        runCatching { wm.updateViewLayout(view, lp) }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    view.removeCallbacks(longRunnable)
                    if (moved) {
                        Cfg.saveHud(svc, lp.x, lp.y)
                    } else if (!longFired) {
                        onTap()
                    }
                }
                MotionEvent.ACTION_CANCEL -> view.removeCallbacks(longRunnable)
            }
            true
        }
    }

    fun showPanel(level: Level, head: String, lines: List<String>, scale: Float) {
        ensurePanel(scale)
        val box = panel ?: return
        val t = title ?: return
        val b = body ?: return
        val tc = textColor(level)
        t.text = head
        t.setTextColor(tc)
        t.textSize = 22f * scale
        b.text = lines.joinToString("\n")
        b.setTextColor(tc)
        b.textSize = 14f * scale
        b.visibility = if (lines.isEmpty()) View.GONE else View.VISIBLE
        box.background = GradientDrawable().apply {
            cornerRadius = dp(14f).toFloat()
            setColor(color(level))
        }
    }

    fun hidePanel() {
        panel?.let { runCatching { wm.removeView(it) } }
        panel = null
        panelLp = null
        title = null
        body = null
    }

    // ---------------- метки в списке ----------------

    private fun ensureLayer() {
        if (chipLayer != null) return
        val layer = FrameLayout(svc)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }
        wm.addView(layer, lp)
        chipLayer = layer
    }

    fun showChips(chips: List<ChipSpec>, scale: Float) {
        if (chips.isEmpty()) {
            clearChips()
            return
        }
        ensureLayer()
        val layer = chipLayer ?: return
        layer.removeAllViews()
        for (c in chips) {
            val tv = TextView(svc).apply {
                text = c.text
                textSize = 13f * scale
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(textColor(c.level))
                setPadding(dp(8f * scale), dp(3f * scale), dp(8f * scale), dp(3f * scale))
                background = GradientDrawable().apply {
                    cornerRadius = dp(10f).toFloat()
                    setColor(color(c.level))
                }
            }
            tv.measure(
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val lp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT)
            lp.leftMargin = Math.max(0, c.right - tv.measuredWidth)
            lp.topMargin = Math.max(0, c.top)
            layer.addView(tv, lp)
        }
    }

    fun clearChips() {
        chipLayer?.let { runCatching { wm.removeView(it) } }
        chipLayer = null
    }

    fun hideAll() {
        hidePanel()
        clearChips()
    }
}
