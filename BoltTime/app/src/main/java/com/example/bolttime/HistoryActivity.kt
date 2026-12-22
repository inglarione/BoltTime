package com.example.bolttime

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class HistoryActivity : Activity() {
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(48))
        }
        val db = HistoryDb.get(this)
        val rides = db.recent(300)

        root.addView(TextView(this).apply {
            text = "История заказов"
            textSize = 24f
            setTypeface(typeface, Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = Stats.summary(rides)
            textSize = 15f
            setPadding(0, dp(8), 0, dp(8))
        })
        root.addView(TextView(this).apply {
            text = "Журнал всех увиденных предложений: " + db.offerCount() + " записей. Он нужен, чтобы найти часы пик, " +
                "выгодные районы и цену за километр."
            textSize = 15f
            setPadding(0, dp(4), 0, dp(8))
        })
        root.addView(Button(this).apply {
            text = "Скопировать журнал предложений (для анализа)"
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val csv = db.offersCsv()
                cm.setPrimaryClip(ClipData.newPlainText("offers", csv))
                Toast.makeText(this@HistoryActivity, "Скопировано (" + csv.length + " символов). Вставьте в чат", Toast.LENGTH_LONG).show()
            }
        })
        root.addView(Button(this).apply {
            text = "Скопировать таблицу поездок (CSV)"
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("rides", db.csv()))
                Toast.makeText(this@HistoryActivity, "Скопировано", Toast.LENGTH_SHORT).show()
            }
        })
        root.addView(Button(this).apply {
            text = "Стереть историю"
            setOnClickListener {
                AlertDialog.Builder(this@HistoryActivity)
                    .setMessage("Стереть всю историю? Автоподстройка начнёт копить данные заново.")
                    .setPositiveButton("Стереть") { _, _ ->
                        db.clear()
                        recreate()
                    }
                    .setNegativeButton("Отмена", null)
                    .show()
            }
        })

        val fmt = SimpleDateFormat("dd.MM HH:mm", Locale.US)
        for (r in rides) {
            val sb = StringBuilder()
            sb.append(fmt.format(Date(r.ts))).append("  ").append(if (r.src == "UKLON") "Uklon" else "Bolt")
            sb.append(if (r.rush) "  час пик" else "")
            when (r.status) {
                RideTracker.CANCEL -> sb.append("  ❌ отменён")
                RideTracker.RESTORED -> sb.append("  ↩ восстановлен по балансу")
                "merged" -> sb.append("  ⚠ несколько заказов в одной записи")
            }
            sb.append("\n")
            sb.append(r.from).append(" → ").append(r.to).append("\n")
            val at = r.actTotal
            sb.append("Прогноз: ").append(Math.round(r.predTotal)).append(" мин")
            val pp = r.predPerHour
            if (pp != null) sb.append(", ").append(Math.round(pp)).append(" ₴/ч")
            sb.append("\n")
            if (at != null) {
                sb.append("Факт: ").append(Math.round(at)).append(" мин")
                val aw = r.actWait
                if (aw != null) sb.append(" (ожидание ").append(String.format(Locale.US, "%.0f", aw)).append(")")
                val ap = r.actPerHour
                if (ap != null) sb.append(", ").append(Math.round(ap)).append(" ₴/ч")
                val earned = r.earned
                if (earned != null) sb.append(", начислено ").append(Math.round(earned)).append(" ₴")
                sb.append("\n")
            }
            root.addView(TextView(this).apply {
                text = sb.toString().trim()
                textSize = 13f
                setPadding(0, dp(10), 0, dp(10))
            })
        }
        setContentView(ScrollView(this).apply { addView(root) })
    }
}
