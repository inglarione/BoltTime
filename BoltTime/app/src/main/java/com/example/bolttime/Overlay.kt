package com.example.bolttime

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView

/** Плашка в углу экрана. Тип TYPE_ACCESSIBILITY_OVERLAY не требует разрешения «Поверх других приложений». */
class Overlay(private val ctx: Context) {
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var tv: TextView? = null

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    fun show(text: String, color: Int) {
        val v = tv ?: TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setOnClickListener { hide() } // тап по плашке закрывает её
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.END
                x = dp(8)
                y = dp(90)
            }
            wm.addView(this, lp)
            tv = this
        }
        v.text = text
        v.background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(color)
        }
    }

    fun hide() {
        tv?.let { runCatching { wm.removeView(it) } }
        tv = null
    }

    companion object {
        val GREY = Color.argb(235, 70, 80, 95)
        val GREEN = Color.argb(235, 30, 140, 70)
        val AMBER = Color.argb(235, 190, 130, 10)
        val RED = Color.argb(235, 190, 40, 40)
    }
}
