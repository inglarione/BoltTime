package com.example.bolttime

import android.content.Context
import android.content.SharedPreferences
import java.time.LocalDate

data class Config(
    val apiKey: String,
    val city: String,
    val region: String,
    val redBelow: Double,
    val greenFrom: Double,
    val waitMin: Double,
    val overheadMin: Double,
    val manualCalib: Double,
    val commCash: Double,
    val commCard: Double,
    val commExtra: Double,
    val uiScale: Double,
    val uklonPkg: String,
    val autoCalib: Boolean,
    val weekendNoRed: Boolean,
    val leftBankWarn: Boolean,
    val probes: Boolean,
    val debug: Boolean,
    val sound: Boolean,
    val details: Boolean = false,
    val ghRepo: String,
    val ghToken: String,
)

class Field(val key: String, val label: String, val def: String, val numeric: Boolean, val secret: Boolean = false)
class BoolField(val key: String, val label: String, val def: Boolean)

object Cfg {
    val FIELDS: List<Field> = listOf(
        Field("apiKey", "Ключ TomTom", "", false),
        Field("city", "Город (добавляется к адресам)", "Київ", false),
        Field("region", "Код страны, 2 буквы", "UA", false),
        Field("red", "Красный, если доход в час ниже (₴)", "500", true),
        Field("green", "Зелёный, если доход в час от (₴)", "600", true),
        Field("wait", "Ожидание пассажира, мин", "4", true),
        Field("overhead", "Запас на посадку и завершение, мин", "2", true),
        Field("calibManual", "Ручная поправка времени дороги (если автоподстройка выключена)", "1.0", true),
        Field("commCash", "Комиссия Uklon, наличные, %", "25", true),
        Field("commCard", "Комиссия Uklon, карта, % (25% Uklon + 2% при выводе на карту)", "27", true),
        Field("commExtra", "Добавка комиссии с 1 января 2027, п.п.", "10", true),
        Field("size", "Размер плашек (1.0 мелко, 1.3 обычно). Ещё можно растянуть двумя пальцами", "1.3", true),
        Field("ghRepo", "Репозиторий для статистики (владелец/имя)", "inglarione/taxi-data", false),
        Field("ghToken", "Токен GitHub для отправки статистики (секрет: вставляйте только сюда)", "", false, true),
        Field("uklonPkg", "Пакет Uklon Driver (пусто = найти автоматически)", "", false),
    )

    val BOOLS: List<BoolField> = listOf(
        BoolField("autoCalib", "Подстраивать время и ожидание по моей истории", true),
        BoolField("weekendNoRed", "В выходные не показывать красный", true),
        BoolField("leftBankWarn", "По будням предупреждать о левом береге", true),
        BoolField("probes", "Следить за пробками по городу (раз в 10 минут)", true),
        BoolField("sound", "Звуковой сигнал, когда заказ зелёный", true),
        BoolField("details", "Подробная плашка (подача, км, комиссия, смена). Выкл = только ₴/час и минуты", false),
        BoolField("debug", "Режим отладки (запоминать тексты экранов)", true),
    )

    /** Смена: начало (первое появление Uklon/Bolt за сегодня после 4:00) и последний заработок по приложениям. */
    private fun shiftDay(ms: Long): String {
        val d = java.util.Calendar.getInstance()
        d.timeInMillis = ms - 4L * 3600_000L
        return String.format(java.util.Locale.US, "%tF", d)
    }

    /** Начало смены не позже самой ранней записи за сегодня (после переустановки оно могло сдвинуться). */
    fun fixShiftStart(c: Context, now: Long) {
        try {
            val start = shiftStart(c, now)
            val db = HistoryDb.get(c)
            val d0 = db.dayStart(now - 4L * 3600_000L) + 4L * 3600_000L
            val first = db.firstTs(d0, now + 1)
            if (first != null && first < start) sp(c).edit().putLong("shift_start", first).apply()
        } catch (e: Exception) {}
    }

    fun shiftStart(c: Context, now: Long): Long {
        val p = sp(c)
        val day = shiftDay(now)
        if (p.getString("shift_day", "") != day) {
            // Если программу переустановили посреди смены, начало берём по самой ранней записи за сегодня.
            var start = now
            try {
                val db = HistoryDb.get(c)
                val d0 = db.dayStart(now - 4L * 3600_000L) + 4L * 3600_000L
                val first = db.firstTs(d0, now + 1)
                if (first != null && first < start) start = first
            } catch (e: Exception) {}
            p.edit().putString("shift_day", day).putLong("shift_start", start)
                .remove("earn_BOLT").remove("earn_UKLON").putInt("shift_rides", 0).putFloat("shift_km", 0f).apply()
            return start
        }
        return p.getLong("shift_start", now)
    }

    fun saveEarning(c: Context, src: String, v: Double) {
        sp(c).edit().putFloat("earn_$src", v.toFloat()).apply()
    }

    /** Последний прочитанный за эту смену баланс или null, если его ещё не было. */
    fun savedEarning(c: Context, src: String): Double? {
        val p = sp(c)
        return if (p.contains("earn_$src")) p.getFloat("earn_$src", 0f).toDouble() else null
    }

    /** true только один раз для каждого ключа. */
    fun once(c: Context, key: String): Boolean {
        val p = sp(c)
        if (p.getBoolean("once_$key", false)) return false
        p.edit().putBoolean("once_$key", true).apply()
        return true
    }

    /** Счётчик заказов и км за смену (обнуляется вместе со сменой). */
    fun addShiftRide(c: Context, km: Double) {
        shiftStart(c, System.currentTimeMillis())
        val p = sp(c)
        p.edit().putInt("shift_rides", p.getInt("shift_rides", 0) + 1)
            .putFloat("shift_km", (p.getFloat("shift_km", 0f) + km).toFloat()).apply()
    }

    fun shiftRides(c: Context): Int = sp(c).getInt("shift_rides", 0)
    fun shiftKm(c: Context): Double = sp(c).getFloat("shift_km", 0f).toDouble()

    fun earnedToday(c: Context): Double {
        val p = sp(c)
        return p.getFloat("earn_BOLT", 0f).toDouble() + p.getFloat("earn_UKLON", 0f).toDouble()
    }

    private fun sp(c: Context): SharedPreferences = c.getSharedPreferences("cfg", Context.MODE_PRIVATE)

    private fun str(p: SharedPreferences, k: String, def: String): String {
        val v = p.getString(k, null)
        return if (v == null || v.isBlank()) def else v.trim()
    }

    private fun dbl(p: SharedPreferences, k: String, def: Double): Double =
        (p.getString(k, "") ?: "").trim().replace(',', '.').toDoubleOrNull() ?: def

    /**
     * 22.12.2026: реальное ожидание выходит около 4 минут, а не 6.
     * Один раз меняем старые значения по умолчанию (если вы их не меняли сами).
     */
    private fun migrate(p: SharedPreferences) {
        if (p.getBoolean("mig_2_18", false)) return
        val e = p.edit()
        val w = (p.getString("wait", "") ?: "").trim()
        if (w == "" || w == "6") e.putString("wait", "4")
        e.putBoolean("mig_2_18", true).apply()
    }

    fun load(c: Context): Config {
        val p = sp(c)
        migrate(p)
        return Config(
            apiKey = (p.getString("apiKey", "") ?: "").trim(),
            city = str(p, "city", "Київ"),
            region = (p.getString("region", "UA") ?: "UA").trim().uppercase(),
            redBelow = dbl(p, "red", 500.0),
            greenFrom = dbl(p, "green", 600.0),
            waitMin = dbl(p, "wait", 4.0),
            overheadMin = dbl(p, "overhead", 2.0),
            manualCalib = dbl(p, "calibManual", 1.0),
            commCash = dbl(p, "commCash", 25.0),
            commCard = dbl(p, "commCard", 27.0),
            commExtra = dbl(p, "commExtra", 10.0),
            uiScale = dbl(p, "size", 1.3).coerceIn(0.6, 2.5),
            uklonPkg = (p.getString("uklonPkg", "") ?: "").trim(),
            autoCalib = p.getBoolean("autoCalib", true),
            weekendNoRed = p.getBoolean("weekendNoRed", true),
            leftBankWarn = p.getBoolean("leftBankWarn", true),
            probes = p.getBoolean("probes", true),
            debug = p.getBoolean("debug", true),
            sound = p.getBoolean("sound", true),
            details = p.getBoolean("details", false),
            ghRepo = str(p, "ghRepo", "inglarione/taxi-data"),
            ghToken = (p.getString("ghToken", "") ?: "").trim(),
        )
    }

    fun rawString(c: Context, key: String, def: String): String = sp(c).getString(key, def) ?: def
    fun rawBool(c: Context, key: String, def: Boolean): Boolean = sp(c).getBoolean(key, def)

    fun save(c: Context, strings: Map<String, String>, bools: Map<String, Boolean>) {
        val e = sp(c).edit()
        for ((k, v) in strings) e.putString(k, v.trim())
        for ((k, v) in bools) e.putBoolean(k, v)
        e.apply()
    }

    fun params(cfg: Config, calib: Double, wait: Double): Params = Params(
        waitMin = wait,
        overheadMin = cfg.overheadMin,
        calib = calib,
        redBelow = cfg.redBelow,
        greenFrom = cfg.greenFrom,
        commCash = cfg.commCash,
        commCard = cfg.commCard,
        commExtra = cfg.commExtra,
        weekendNoRed = cfg.weekendNoRed,
        leftBankWarn = cfg.leftBankWarn,
    )

    // ---- режим «еду домой» (левый берег разрешён), включается на 3 часа ----
    /** Продлевает режим «домой» минимум до now+ms (если он уже длиннее, ничего не меняет). */
    fun extendHome(c: Context, ms: Long) {
        val until = System.currentTimeMillis() + ms
        if (sp(c).getLong("homeUntil", 0L) < until) sp(c).edit().putLong("homeUntil", until).apply()
    }

    fun homeActive(c: Context): Boolean = System.currentTimeMillis() < sp(c).getLong("homeUntil", 0L)

    fun setHome(c: Context, on: Boolean) {
        sp(c).edit().putLong("homeUntil", if (on) System.currentTimeMillis() + 3L * 3600L * 1000L else 0L).apply()
    }

    // ---- положение и размер плашек: отдельно для Uklon и Bolt ----
    /** Сохранённое положение (левый верхний угол в пикселях экрана) или null. */
    fun hudPos(c: Context, tag: String): IntArray? {
        val p = sp(c)
        if (!p.contains("hx_$tag")) return null
        return intArrayOf(p.getInt("hx_$tag", 0), p.getInt("hy_$tag", 0))
    }

    fun saveHudPos(c: Context, tag: String, x: Int, y: Int) {
        sp(c).edit().putInt("hx_$tag", x).putInt("hy_$tag", y).apply()
    }

    fun hudScale(c: Context, tag: String): Float = sp(c).getFloat("hs_$tag", 1f)

    fun saveHudScale(c: Context, tag: String, v: Float) {
        sp(c).edit().putFloat("hs_$tag", v).apply()
    }

    // ---- отправка статистики ----
    fun syncId(c: Context, table: String): Long = sp(c).getLong("sync_$table", 0L)
    fun setSyncId(c: Context, table: String, v: Long) {
        sp(c).edit().putLong("sync_$table", v).apply()
    }
    fun syncStatus(c: Context): String = sp(c).getString("sync_status", "ещё не отправляли") ?: ""
    fun setSyncStatus(c: Context, v: String) {
        sp(c).edit().putString("sync_status", v).apply()
    }

    // ---- счётчик запросов к TomTom за сутки ----
    fun quotaToday(c: Context): Int {
        val p = sp(c)
        return if (p.getString("q_day", "") == LocalDate.now().toString()) p.getInt("q_cnt", 0) else 0
    }

    fun quotaAdd(c: Context, n: Int) {
        val p = sp(c)
        val today = LocalDate.now().toString()
        val cur = if (p.getString("q_day", "") == today) p.getInt("q_cnt", 0) else 0
        p.edit().putString("q_day", today).putInt("q_cnt", cur + n).apply()
    }

    // ---- дампы экрана для отладки ----
    fun saveDump(c: Context, slot: String, text: String) {
        sp(c).edit().putString("dump_$slot", text).apply()
    }

    fun allDumps(c: Context): String {
        val p = sp(c)
        val keys = p.all.keys.filter { it.startsWith("dump_") }.sorted()
        val sb = StringBuilder()
        for (k in keys) {
            sb.append("##### ").append(k.removePrefix("dump_")).append("\n")
            sb.append(p.getString(k, "")).append("\n\n")
        }
        return sb.toString()
    }

    fun clearDumps(c: Context) {
        val p = sp(c)
        val e = p.edit()
        for (k in p.all.keys.toList()) if (k.startsWith("dump_")) e.remove(k)
        e.apply()
    }
}
