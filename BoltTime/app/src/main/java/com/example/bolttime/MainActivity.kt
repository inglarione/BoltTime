package com.example.bolttime

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var dumpView: TextView
    private val edits = LinkedHashMap<String, EditText>()
    private val checks = LinkedHashMap<String, CheckBox>()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(48))
        }

        fun label(t: String, size: Float = 14f, bold: Boolean = false): TextView =
            TextView(this).apply {
                text = t
                textSize = size
                if (bold) setTypeface(typeface, Typeface.BOLD)
                setPadding(0, dp(10), 0, dp(4))
            }.also { root.addView(it) }

        fun button(t: String, onClick: () -> Unit): Button =
            Button(this).apply {
                text = t
                setOnClickListener { onClick() }
            }.also { root.addView(it) }

        label("Uklon/Bolt", 26f, true)
        status = label("")

        label("Включение (один раз)", 18f, true)
        button("1. Разрешить геолокацию (выберите «Всегда»)") { requestLocation() }
        button("2. Включить службу доступности «Uklon/Bolt»") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        label("Настройки", 18f, true)
        for (f in Cfg.FIELDS) {
            label(f.label, 13f)
            val e = EditText(this).apply {
                setText(Cfg.rawString(this@MainActivity, f.key, f.def))
                inputType = if (f.numeric) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                    else if (f.secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    else InputType.TYPE_CLASS_TEXT
                hint = f.def
            }
            root.addView(e)
            edits[f.key] = e
        }
        for (b in Cfg.BOOLS) {
            val c = CheckBox(this).apply {
                text = b.label
                isChecked = Cfg.rawBool(this@MainActivity, b.key, b.def)
            }
            root.addView(c)
            checks[b.key] = c
        }
        button("Сохранить") {
            save()
            Toast.makeText(this, "Сохранено", Toast.LENGTH_SHORT).show()
            refresh()
        }

        label("Проверка без заказа", 18f, true)
        val ta = EditText(this).apply { hint = "Точка A (откуда ехать пассажиру)" }
        val tb = EditText(this).apply { hint = "Точка B (куда)" }
        val tp = EditText(this).apply {
            hint = "Цена, ₴ (после комиссии)"
            setText("250")
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        root.addView(ta)
        root.addView(tb)
        root.addView(tp)
        button("Проверить расчёт") {
            save()
            val s = OrderAccessibilityService.instance
            if (s == null) {
                Toast.makeText(this, "Сначала включите службу доступности", Toast.LENGTH_LONG).show()
            } else {
                val price = tp.text.toString().replace(',', '.').toDoubleOrNull() ?: 250.0
                s.runTest(ta.text.toString(), tb.text.toString(), price)
                Toast.makeText(this, "Сверните приложение: плашка появится на экране на 30 секунд", Toast.LENGTH_LONG).show()
            }
        }

        label("История и статистика", 18f, true)
        button("Отправить статистику на GitHub сейчас") {
            save()
            Toast.makeText(this, "Отправляю…", Toast.LENGTH_SHORT).show()
            Thread {
                val msg = try {
                    Uploader.sync(this)
                } catch (e: Exception) {
                    "ошибка: " + (e.message ?: "?")
                }
                runOnUiThread {
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                    refresh()
                }
            }.start()
        }
        button("Открыть историю заказов") { startActivity(Intent(this, HistoryActivity::class.java)) }

        label("Калибровка (если что-то не читается)", 18f, true)
        button("Показать, что видно на экранах") {
            dumpView.text = Cfg.allDumps(this).ifBlank {
                "Пока пусто. Включите отладку, откройте Uklon или Bolt с заказом, затем вернитесь сюда."
            }
        }
        button("Скопировать всё в буфер обмена") {
            val text = Cfg.allDumps(this)
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("dump", text))
            Toast.makeText(this, "Скопировано (" + text.length + " символов). Вставьте в чат", Toast.LENGTH_LONG).show()
        }
        button("Стереть записанные экраны") {
            Cfg.clearDumps(this)
            dumpView.text = ""
        }
        dumpView = label("", 11f)
        dumpView.typeface = Typeface.MONOSPACE

        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun save() {
        val sv = LinkedHashMap<String, String>()
        for ((k, e) in edits) sv[k] = e.text.toString()
        val bv = LinkedHashMap<String, Boolean>()
        for ((k, c) in checks) bv[k] = c.isChecked
        Cfg.save(this, sv, bv)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun refresh() {
        val fine = granted(Manifest.permission.ACCESS_FINE_LOCATION)
        val bg = Build.VERSION.SDK_INT < 29 || granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        val svc = OrderAccessibilityService.instance
        val sb = StringBuilder()
        sb.append("Геолокация: ").append(if (fine) "✅" else "❌").append("\n")
        sb.append("Геолокация «всегда»: ").append(if (bg) "✅" else "❌").append("\n")
        sb.append("Служба доступности: ").append(if (svc != null) "✅ работает" else "❌ выключена").append("\n")
        sb.append("Статистика на GitHub: ").append(Cfg.syncStatus(this)).append("\n")
        if (svc != null) sb.append(svc.status())
        status.text = sb.toString()
    }

    private fun requestLocation() {
        if (!granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            requestPermissions(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 1
            )
        } else if (Build.VERSION.SDK_INT >= 29 && !granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)) {
            Toast.makeText(this, "Выберите «Разрешить всегда»", Toast.LENGTH_LONG).show()
            requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 2)
        }
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        refresh()
        if (code == 1 && granted(Manifest.permission.ACCESS_FINE_LOCATION)) requestLocation()
    }
}
