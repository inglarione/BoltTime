package com.example.bolttime

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.Locale

/** История заказов: прогноз и фактическое время. */
class HistoryDb private constructor(ctx: Context) : SQLiteOpenHelper(ctx, "history.db", null, 1) {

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
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    fun insert(r: Ride) {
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
        if (r.actMove != null) v.put("act_move", r.actMove)
        if (r.actWait != null) v.put("act_wait", r.actWait)
        if (r.actTotal != null) v.put("act_total", r.actTotal)
        if (r.actPerHour != null) v.put("act_per_hour", r.actPerHour)
        v.put("rush", if (r.rush) 1 else 0)
        v.put("left_warn", if (r.leftWarn) 1 else 0)
        writableDatabase.insert("rides", null, v)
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

    fun csv(): String {
        val sb = StringBuilder("ts,src,net,pred_total,pred_move_raw,pred_wait,pred_per_hour,act_move,act_wait,act_total,act_per_hour,rush,left_warn,from,to\n")
        for (r in recent(2000).reversed()) {
            fun d(v: Double?): String = if (v == null) "" else String.format(Locale.US, "%.1f", v)
            sb.append(r.ts).append(',').append(r.src).append(',').append(d(r.net)).append(',')
                .append(d(r.predTotal)).append(',').append(d(r.predMoveRaw)).append(',').append(d(r.predWait)).append(',')
                .append(d(r.predPerHour)).append(',').append(d(r.actMove)).append(',').append(d(r.actWait)).append(',')
                .append(d(r.actTotal)).append(',').append(d(r.actPerHour)).append(',')
                .append(if (r.rush) 1 else 0).append(',').append(if (r.leftWarn) 1 else 0).append(',')
                .append('"').append(r.from.replace('"', '\'')).append("\",\"").append(r.to.replace('"', '\'')).append("\"\n")
        }
        return sb.toString()
    }
}
