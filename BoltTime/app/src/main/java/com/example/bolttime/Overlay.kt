package com.example.bolttime

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ScaleGestureDetector
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

class ChipSpec(val text: String, val level: Level, val right: Int, val top: Int)

/**
 * Три вещи на экране:
 *  - плашка Uklon и плашка Bolt, каждая со своими подробностями; двигаются пальцем,
 *    растягиваются двумя пальцами, тап скрывает, долгое нажатие = «еду домой»;
 *  - маленькие цветные метки рядом с карточками списка Uklon (не ловят нажатия).
 * Тип TYPE_ACCESSIBILITY_OVERLAY не требует разрешения «Поверх других приложений».
 */
class Hud(private val svc: AccessibilityService, private val onTap: (Src) -> Unit, private val onLong: () -> Unit) {
    private val wm = svc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val dm get() = svc.resources.displayMetrics

    private class Panel(val src: Src, val box: LinearLayout, val lp: WindowManager.LayoutParams, val title: TextView, val body: TextView) {
        var base = 1f
        var user = 1f
    }

    private val panels = HashMap<Src, Panel>()
    private var chipLayer: FrameLayout? = null

    private fun dp(v: Float) = (v * dm.density).toInt()

    fun color(l: Level): Int = when (l) {
        Level.GREEN -> Color.argb(240, 27, 130, 62)
        Level.YELLOW -> Color.argb(240, 245, 183, 0)
        Level.RED -> Color.argb(240, 200, 38, 38)
        Level.GREY -> Color.argb(235, 70, 84, 100)
    }

    private fun textColor(l: Level): Int = if (l == Level.YELLOW) Color.rgb(30, 30, 30) else Color.WHITE

    private fun tag(src: Src): String = src.name

    // ---------------- плашки ----------------

    private fun applySize(p: Panel) {
        val sc = p.base * p.user
        p.title.textSize = 26f * sc
        p.body.textSize = 16f * sc
        p.box.setPadding(dp(14f * sc), dp(8f * sc), dp(14f * sc), dp(10f * sc))
    }

    /** win — рамка окна приложения; по ней выбирается место, пока вы плашку не двигали. */
    private fun ensurePanel(src: Src, win: IntArray?): Panel {
        val ex = panels[src]
        if (ex != null) return ex
        val t = TextView(svc).apply { setTypeface(typeface, Typeface.BOLD) }
        val b = TextView(svc)
        val box = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            addView(t)
            addView(b)
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }
        val saved = Cfg.hudPos(svc, tag(src))
        if (saved != null) {
            lp.x = saved[0]
            lp.y = saved[1]
        } else {
            val w = win ?: intArrayOf(0, 0, dm.widthPixels, dm.heightPixels)
            val ww = w[2] - w[0]
            val wh = w[3] - w[1]
            if (src == Src.UKLON) {
                lp.x = w[0] + (ww * 0.03f).toInt()
                lp.y = w[1] + (wh * 0.50f).toInt()
            } else {
                lp.x = w[0] + (ww * 0.45f).toInt()
                lp.y = w[1] + (wh * 0.38f).toInt()
            }
        }
        val panel = Panel(src, box, lp, t, b)
        panel.user = Cfg.hudScale(svc, tag(src))
        attachTouch(panel)
        wm.addView(box, lp)
        panels[src] = panel
        return panel
    }

    private fun attachTouch(p: Panel) {
        val slop = ViewConfiguration.get(svc).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        var longFired = false
        var scaled = false
        val longRunnable = Runnable {
            if (!moved && !scaled) {
                longFired = true
                onLong()
            }
        }
        val detector = ScaleGestureDetector(svc, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                p.user = Math.max(0.5f, Math.min(3.0f, p.user * d.scaleFactor))
                applySize(p)
                return true
            }
        })
        p.box.setOnTouchListener { view, ev ->
            detector.onTouchEvent(ev)
            if (detector.isInProgress || ev.pointerCount > 1) {
                scaled = true
                view.removeCallbacks(longRunnable)
            }
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    startX = p.lp.x
                    startY = p.lp.y
                    moved = false
                    longFired = false
                    scaled = false
                    view.postDelayed(longRunnable, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!scaled) {
                        val dx = ev.rawX - downX
                        val dy = ev.rawY - downY
                        if (!moved && (Math.abs(dx) > slop || Math.abs(dy) > slop)) {
                            moved = true
                            view.removeCallbacks(longRunnable)
                        }
                        if (moved) {
                            p.lp.x = Math.max(0, startX + dx.toInt())
                            p.lp.y = Math.max(0, startY + dy.toInt())
                            try { wm.updateViewLayout(view, p.lp) } catch (e: Exception) {}
                        }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    view.removeCallbacks(longRunnable)
                    if (scaled) {
                        Cfg.saveHudScale(svc, tag(p.src), p.user)
                    } else if (moved) {
                        Cfg.saveHudPos(svc, tag(p.src), p.lp.x, p.lp.y)
                    } else if (!longFired) {
                        onTap(p.src)
                    }
                }
                MotionEvent.ACTION_CANCEL -> view.removeCallbacks(longRunnable)
            }
            true
        }
    }

    fun showPanel(src: Src, level: Level, head: String, lines: List<String>, base: Float, win: IntArray?) {
        val p = ensurePanel(src, win)
        p.base = base
        applySize(p)
        val tc = textColor(level)
        p.title.text = head
        p.title.setTextColor(tc)
        // «Подпись: значение» — подпись жирным, чтобы глаз сразу находил нужную строку.
        val sb = SpannableStringBuilder()
        for ((i, line) in lines.withIndex()) {
            if (i > 0) sb.append("\n")
            val start = sb.length
            sb.append(line)
            val colon = line.indexOf(": ")
            if (colon in 1..24) sb.setSpan(StyleSpan(Typeface.BOLD), start, start + colon + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        p.body.text = sb
        p.body.setTextColor(tc)
        p.body.visibility = if (lines.isEmpty()) View.GONE else View.VISIBLE
        p.box.background = GradientDrawable().apply {
            cornerRadius = dp(14f).toFloat()
            setColor(color(level))
        }
    }

    fun hidePanel(src: Src) {
        val p = panels.remove(src) ?: return
        try { wm.removeView(p.box) } catch (e: Exception) {}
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
        chipLayer?.let { try { wm.removeView(it) } catch (e: Exception) {} }
        chipLayer = null
    }

    fun hideAll() {
        hidePanel(Src.BOLT)
        hidePanel(Src.UKLON)
        clearChips()
    }
}
