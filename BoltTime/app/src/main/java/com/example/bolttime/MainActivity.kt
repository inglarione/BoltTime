package com.example.bolttime

import android.Manifest
import android.app.Activity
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

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val cfg = Cfg.load(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(40))
        }

        fun label(t: String, size: Float = 14f, bold: Boolean = false): TextView =
            TextView(this).apply {
                text = t
                textSize = size
                if (bold) setTypeface(typeface, Typeface.BOLD)
                setPadding(0, dp(10), 0, dp(4))
            }.also { root.addView(it) }

        fun input(h: String, value: String, type: Int = InputType.TYPE_CLASS_TEXT): EditText =
            EditText(this).apply {
                hint = h
                setText(value)
                inputType = type
            }.also { root.addView(it) }

        fun button(t: String, onClick: () -> Unit): Button =
            Button(this).apply {
                text = t
                setOnClickListener { onClick() }
            }.also { root.addView(it) }

        label("Bolt Time", 24f, true)
        status = label("")
        button("1. Разрешить геолокацию") { requestLocation() }
        button("2. Включить службу доступности") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        label("Настройки", 18f, true)
        val key = input("Google API key (включён Routes API)", cfg.apiKey)
        val city = input("Город (добавляется к адресам)", cfg.city)
        val region = input("Код страны, 2 буквы (необязательно)", cfg.region)
        val target = input(
            "Целевой доход в час (0 = не красить)",
            if (cfg.targetPerHour > 0) cfg.targetPerHour.toString() else "",
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        )
        val debug = CheckBox(this).apply {
            text = "Режим отладки (запоминать тексты с экрана Bolt)"
            isChecked = cfg.debug
        }.also { root.addView(it) }

        fun save() {
            Cfg.save(
                this@MainActivity,
                key.text.toString(), city.text.toString(), region.text.toString(),
                target.text.toString(), debug.isChecked
            )
        }
        button("Сохранить") {
            save()
            Toast.makeText(this, "Сохранено", Toast.LENGTH_SHORT).show()
        }

        label("Тест без Bolt", 18f, true)
        val ta = input("Точка A (адрес)", "")
        val tb = input("Точка B (адрес)", "")
        button("Проверить расчёт") {
            save()
            val s = OrderAccessibilityService.instance
            if (s == null) {
                Toast.makeText(this, "Сначала включите службу доступности", Toast.LENGTH_LONG).show()
            } else {
                s.runTest(ta.text.toString(), tb.text.toString())
                Toast.makeText(this, "Смотрите плашку в углу экрана", Toast.LENGTH_SHORT).show()
            }
        }

        label("Калибровка", 18f, true)
        button("Показать, что видно на экране Bolt") {
            dumpView.text = Cfg.dump(this).ifBlank { "Пока пусто. Включите отладку, откройте Bolt с заказом, вернитесь сюда." }
        }
        dumpView = label("", 12f)

        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun refresh() {
        val fine = granted(Manifest.permission.ACCESS_FINE_LOCATION)
        val bg = Build.VERSION.SDK_INT < 29 || granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        val svc = OrderAccessibilityService.instance != null
        status.text = "Геолокация: ${if (fine) "✅" else "❌"}\n" +
            "Геолокация «всегда»: ${if (bg) "✅" else "❌"}\n" +
            "Служба доступности: ${if (svc) "✅ работает" else "❌ выключена"}"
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
