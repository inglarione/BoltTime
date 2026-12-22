package com.example.bolttime

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.Locale

/** История заказов: прогноз и фактическое время. */
class HistoryDb private constructor(ctx: Context) : SQLiteOpenHelper(ctx, "history.db", null, 6) {

    companion object {
        @Volatile
        private var inst: HistoryDb? = null

        fun get(ctx: Context): HistoryDb {
            val i = inst
            if (i != null) return i
            return synchronized(this) {
                val j = inst
                if (j != null) {
                    j
                } else {
                    val created = HistoryDb(ctx.applicationContext)
                    inst = created
                    created
                }
            }
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE rides (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER, src TEXT, from_addr TEXT, to_addr TEXT, " +
                "net REAL, pred_total REAL, pred_move_raw REAL, pred_wait REAL, pred_per_hour REAL, " +
                "act_move REAL, act_wait REAL, act_total REAL, act_per_hour REAL, rush INTEGER, left_warn INTEGER)"
        )
        createOffers(db)
        createEarnings(db)
        addWaze(db)
        addStatus(db)
    }

    private fun addStatus(db: SQLiteDatabase) {
        for (col in listOf("earned REAL", "status TEXT")) {
            try { db.execSQL("ALTER TABLE rides ADD COLUMN " + col) } catch (e: Exception) {}
        }
    }

    private fun addWaze(db: SQLiteDatabase) {
        for (col in listOf("waze_pick", "waze_trip", "paid", "from_d", "to_d", "pred_pick", "pred_trip", "act_pick", "act_trip", "stops")) {
            try { db.execSQL("ALTER TABLE rides ADD COLUMN $col " + (if (col.endsWith("_d")) "TEXT" else "REAL")) } catch (e: Exception) {}
        }
    }

    private fun createEarnings(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS earnings (id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER, src TEXT, amount REAL, promo INTEGER)")
    }

    /** Заработок за сегодня, как его показывает само приложение такси. */
    fun insertEarning(ts: Long, src: String, amount: Double, promo: Int?) {
        val v = ContentValues()
        v.put("ts", ts); v.put("src", src); v.put("amount", amount)
        if (promo != null) v.put("promo", promo)
        writableDatabase.insert("earnings", null, v)
    }

    /** Самая ранняя запись за сутки (для начала смены после переустановки). */
    fun firstTs(from: Long, to: Long): Long? {
        var best: Long? = null
        for (t in listOf("offers", "rides", "earnings")) {
            val c = readableDatabase.rawQuery("SELECT MIN(ts) FROM $t WHERE ts >= ? AND ts < ?", arrayOf(from.toString(), to.toString()))
            try { if (c.moveToFirst() && !c.isNull(0)) { val v = c.getLong(0); if (best == null || v < best!!) best = v } } finally { c.close() }
        }
        return best
    }

    fun earningsCsv(from: Long, to: Long): String {
        val sb = StringBuilder("ts,src,amount,promo_comm\n")
        val c = readableDatabase.rawQuery("SELECT ts, src, amount, promo FROM earnings WHERE ts >= ? AND ts < ? ORDER BY ts",
            arrayOf(from.toString(), to.toString()))
        val f = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        try {
            while (c.moveToNext()) {
                sb.append(f.format(java.util.Date(c.getLong(0)))).append(',').append(c.getString(1)).append(',')
                    .append(String.format(Locale.US, "%.2f", c.getDouble(2))).append(',')
                    .append(if (c.isNull(3)) "" else c.getInt(3).toString()).append('\n')
            }
        } finally { c.close() }
        return sb.toString()
    }

    private fun createOffers(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS offers (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER, src TEXT, from_d TEXT, to_d TEXT, " +
                "net REAL, gross REAL, pick_km REAL, trip_km REAL, per_km REAL, per_hour REAL, level TEXT, " +
                "rush INTEGER, traffic REAL, listed INTEGER, left_drop INTEGER)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createOffers(db)
        if (oldVersion < 3) createEarnings(db)
        if (oldVersion < 6) {
            // Обе ветки версий (2.16–2.19 и 2.17 с учётом по балансу) приходят сюда: добавляем все колонки.
            addWaze(db)
            addStatus(db)
            // Старые ошибки: отмены, записанные как поездки, и несколько заказов подряд в одной записи.
            db.execSQL("UPDATE rides SET status = 'cancel', act_per_hour = NULL WHERE status IS NULL AND act_move IS NOT NULL AND pred_move_raw > 5 AND act_move < pred_move_raw * 0.4")
            db.execSQL("UPDATE rides SET status = 'merged', act_per_hour = NULL WHERE status IS NULL AND act_move IS NOT NULL AND pred_move_raw > 5 AND act_move > pred_move_raw * 2.5")
            db.execSQL("UPDATE rides SET act_wait = NULL, act_move = NULL WHERE act_wait < 0")
        }
    }

    /** Журнал всех увиденных предложений (не только принятых): для анализа часов пик, цен за км и районов. */
    fun insertOffer(ts: Long, src: String, fromD: String, toD: String, net: Double?, gross: Double?, pickKm: Double,
                    tripKm: Double, perHour: Double?, level: String, rush: Boolean, traffic: Double?, listed: Boolean, leftDrop: Boolean) {
        val v = ContentValues()
        v.put("ts", ts)
        v.put("src", src)
        v.put("from_d", fromD)
        v.put("to_d", toD)
        if (net != null) v.put("net", net)
        if (gross != null) v.put("gross", gross)
        v.put("pick_km", pickKm)
        v.put("trip_km", tripKm)
        val km = pickKm + tripKm
        if (net != null && km > 0.1) v.put("per_km", net / km)
        if (perHour != null) v.put("per_hour", perHour)
        v.put("level", level)
        v.put("rush", if (rush) 1 else 0)
        if (traffic != null) v.put("traffic", traffic)
        v.put("listed", if (listed) 1 else 0)
        v.put("left_drop", if (leftDrop) 1 else 0)
        writableDatabase.insert("offers", null, v)
    }

    fun offerCount(): Int {
        val c = readableDatabase.rawQuery("SELECT COUNT(*) FROM offers", null)
        try {
            return if (c.moveToFirst()) c.getInt(0) else 0
        } finally {
            c.close()
        }
    }

    fun clearOffers() {
        writableDatabase.delete("offers", null, null)
    }

    fun maxId(table: String): Long {
        val c = readableDatabase.rawQuery("SELECT MAX(id) FROM $table", null)
        try {
            return if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else 0L
        } finally {
            c.close()
        }
    }

    fun dayStart(ts: Long): Long {
        val cal = java.util.Calendar.getInstance()
        cal.timeInMillis = ts
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
        cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    fun nextDay(dayStart: Long): Long = dayStart(dayStart + 26L * 3600L * 1000L)

    /** Дни (начало суток), в которых появились записи новее afterId. */
    fun dirtyDays(table: String, afterId: Long): List<Long> {
        val days = java.util.TreeSet<Long>()
        val c = readableDatabase.rawQuery("SELECT ts FROM $table WHERE id > ?", arrayOf(afterId.toString()))
        try {
            while (c.moveToNext()) days.add(dayStart(c.getLong(0)))
        } finally {
            c.close()
        }
        return days.toList()
    }

    fun offersCsv(from: Long = 0L, to: Long = Long.MAX_VALUE, anon: Boolean = false): String {
        val sb = StringBuilder("time,weekday,src,from,to,net,gross,pick_km,trip_km,net_per_km,per_hour,level,rush,traffic,listed,left_drop\n")
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val c = readableDatabase.rawQuery(
            "SELECT * FROM offers WHERE ts >= ? AND ts < ? ORDER BY id DESC LIMIT 5000",
            arrayOf(from.toString(), to.toString())
        )
        try {
            val rows = ArrayList<String>()
            while (c.moveToNext()) {
                fun d(name: String): String {
                    val i = c.getColumnIndexOrThrow(name)
                    return if (c.isNull(i)) "" else String.format(Locale.US, "%.1f", c.getDouble(i))
                }
                fun t(name: String): String = (c.getString(c.getColumnIndexOrThrow(name)) ?: "").replace('"', '\'').replace(',', ' ')
                fun place(name: String): String = if (anon) AddrNorm.coarse(t(name)) else t(name)
                val ts = c.getLong(c.getColumnIndexOrThrow("ts"))
                val cal = java.util.Calendar.getInstance()
                cal.timeInMillis = ts
                val wd = intArrayOf(7, 1, 2, 3, 4, 5, 6)[cal.get(java.util.Calendar.DAY_OF_WEEK) - 1]
                rows.add(
                    fmt.format(java.util.Date(ts)) + "," + wd + "," + t("src") + ",\"" + place("from_d") + "\",\"" + place("to_d") + "\"," +
                        d("net") + "," + d("gross") + "," + d("pick_km") + "," + d("trip_km") + "," + d("per_km") + "," + d("per_hour") + "," +
                        t("level") + "," + c.getInt(c.getColumnIndexOrThrow("rush")) + "," + d("traffic") + "," +
                        c.getInt(c.getColumnIndexOrThrow("listed")) + "," + c.getInt(c.getColumnIndexOrThrow("left_drop"))
                )
            }
            for (r in rows.reversed()) sb.append(r).append('\n')
        } finally {
            c.close()
        }
        return sb.toString()
    }

    fun insert(r: Ride): Long = writableDatabase.insert("rides", null, values(r))

    fun update(r: Ride) {
        writableDatabase.update("rides", values(r), "id = ?", arrayOf(r.id.toString()))
    }

    private fun values(r: Ride): ContentValues {
        val v = ContentValues()
        v.put("ts", r.ts)
        v.put("src", r.src)
        v.put("from_addr", r.from)
        v.put("to_addr", r.to)
        if (r.net != null) v.put("net", r.net)
        v.put("pred_total", r.predTotal)
        v.put("pred_move_raw", r.predMoveRaw)
        v.put("pred_wait", r.predWait)
        if (r.predPerHour != null) v.put("pred_per_hour", r.predPerHour)
        v.put("act_move", r.actMove)
        v.put("act_wait", r.actWait)
        v.put("act_total", r.actTotal)
        v.put("act_per_hour", r.actPerHour)
        v.put("rush", if (r.rush) 1 else 0)
        v.put("left_warn", if (r.leftWarn) 1 else 0)
        if (r.wazePick != null) v.put("waze_pick", r.wazePick)
        if (r.wazeTrip != null) v.put("waze_trip", r.wazeTrip)
        if (r.paid != null) v.put("paid", r.paid)
        if (r.fromD != null) v.put("from_d", r.fromD)
        if (r.toD != null) v.put("to_d", r.toD)
        if (r.predPick != null) v.put("pred_pick", r.predPick)
        if (r.predTrip != null) v.put("pred_trip", r.predTrip)
        if (r.actPick != null) v.put("act_pick", r.actPick)
        if (r.actTrip != null) v.put("act_trip", r.actTrip)
        v.put("stops", r.stops)
        if (r.earned != null) v.put("earned", r.earned)
        if (r.status != null) v.put("status", r.status)
        return v
    }

    private fun dbl(c: Cursor, name: String): Double? {
        val i = c.getColumnIndexOrThrow(name)
        return if (c.isNull(i)) null else c.getDouble(i)
    }

    fun recent(n: Int): List<Ride> {
        val out = ArrayList<Ride>()
        val c = readableDatabase.rawQuery("SELECT * FROM rides ORDER BY id DESC LIMIT ?", arrayOf(n.toString()))
        try {
            while (c.moveToNext()) {
                out.add(
                    Ride(
                        id = c.getLong(c.getColumnIndexOrThrow("id")),
                        ts = c.getLong(c.getColumnIndexOrThrow("ts")),
                        src = c.getString(c.getColumnIndexOrThrow("src")) ?: "",
                        from = c.getString(c.getColumnIndexOrThrow("from_addr")) ?: "",
                        to = c.getString(c.getColumnIndexOrThrow("to_addr")) ?: "",
                        net = dbl(c, "net"),
                        predTotal = dbl(c, "pred_total") ?: 0.0,
                        predMoveRaw = dbl(c, "pred_move_raw") ?: 0.0,
                        predWait = dbl(c, "pred_wait") ?: 0.0,
                        predPerHour = dbl(c, "pred_per_hour"),
                        actMove = dbl(c, "act_move"),
                        actWait = dbl(c, "act_wait"),
                        actTotal = dbl(c, "act_total"),
                        actPerHour = dbl(c, "act_per_hour"),
                        rush = c.getInt(c.getColumnIndexOrThrow("rush")) == 1,
                        leftWarn = c.getInt(c.getColumnIndexOrThrow("left_warn")) == 1,
                        wazePick = dbl(c, "waze_pick"),
                        wazeTrip = dbl(c, "waze_trip"),
                        paid = dbl(c, "paid"),
                        fromD = c.getString(c.getColumnIndexOrThrow("from_d")),
                        toD = c.getString(c.getColumnIndexOrThrow("to_d")),
                        predPick = dbl(c, "pred_pick"), predTrip = dbl(c, "pred_trip"),
                        actPick = dbl(c, "act_pick"), actTrip = dbl(c, "act_trip"),
                        stops = dbl(c, "stops")?.toInt() ?: 0,
                        earned = dbl(c, "earned"),
                        status = c.getString(c.getColumnIndexOrThrow("status")),
                    )
                )
            }
        } finally {
            c.close()
        }
        return out
    }

    fun clear() {
        writableDatabase.delete("rides", null, null)
    }

    fun csv(): String = ridesCsv(0L, Long.MAX_VALUE, false)

    fun ridesCsv(from: Long, to: Long, anon: Boolean): String {
        val sb = StringBuilder("ts,src,net,pred_total,pred_move_raw,pred_wait,pred_per_hour,act_move,act_wait,act_total,act_per_hour,rush,left_warn,from,to,waze_pick,waze_trip,paid,from_d,to_d,end,pred_pick,act_pick,pred_trip,act_trip,stops,earned,status\n")
        fun place(v: String): String = (if (anon) AddrNorm.coarse(v) else v).replace('"', '\'')
        for (r in recent(5000).filter { it.ts >= from && it.ts < to }.reversed()) {
            fun d(v: Double?): String = if (v == null) "" else String.format(Locale.US, "%.1f", v)
            val time = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(java.util.Date(r.ts))
            sb.append(time).append(',').append(r.src).append(',').append(d(r.net)).append(',')
                .append(d(r.predTotal)).append(',').append(d(r.predMoveRaw)).append(',').append(d(r.predWait)).append(',')
                .append(d(r.predPerHour)).append(',').append(d(r.actMove)).append(',').append(d(r.actWait)).append(',')
                .append(d(r.actTotal)).append(',').append(d(r.actPerHour)).append(',')
                .append(if (r.rush) 1 else 0).append(',').append(if (r.leftWarn) 1 else 0).append(',')
                .append('"').append(place(r.from)).append("\",\"").append(place(r.to)).append("\",")
                .append(d(r.wazePick)).append(',').append(d(r.wazeTrip)).append(',').append(d(r.paid)).append(',')
                .append('"').append((r.fromD ?: "").replace('"', '\'')).append("\",\"").append((r.toD ?: "").replace('"', '\'')).append("\",")
                .append(if (r.actTotal != null) java.text.SimpleDateFormat("HH:mm", Locale.US).format(java.util.Date(r.ts + (r.actTotal * 60000).toLong())) else "").append(',')
                .append(d(r.predPick)).append(',').append(d(r.actPick)).append(',').append(d(r.predTrip)).append(',')
                .append(d(r.actTrip)).append(',').append(r.stops).append(',')
                .append(d(r.earned)).append(',').append(r.status ?: "").append('\n')
        }
        return sb.toString()
    }
}
