package com.example.bolttime

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Отправляет статистику в репозиторий на GitHub: по одному файлу на день.
 * Адреса обрезаются до улицы (без номера дома), точных координат нет.
 */
object Uploader {
    private const val API = "https://api.github.com"

    fun configured(cfg: Config): Boolean = cfg.ghToken.isNotBlank() && cfg.ghRepo.contains('/')

    private class Resp(val code: Int, val text: String)

    private fun call(cfg: Config, method: String, url: String, body: String?): Resp {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 10000
            c.readTimeout = 25000
            c.setRequestProperty("Authorization", "Bearer " + cfg.ghToken)
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty("User-Agent", "UklonBolt")
            c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            return Resp(code, text)
        } finally {
            c.disconnect()
        }
    }

    private fun fail(r: Resp): Nothing {
        val msg = try {
            JSONObject(r.text).optString("message", "")
        } catch (e: Exception) {
            ""
        }
        val hint = when (r.code) {
            401 -> " (токен неверный или истёк)"
            403 -> " (у токена нет права записи)"
            404 -> " (репозиторий не найден или токен к нему не подключён)"
            else -> ""
        }
        throw IllegalStateException("GitHub " + r.code + ": " + msg + hint)
    }

    private fun put(cfg: Config, path: String, content: String) {
        val base = API + "/repos/" + cfg.ghRepo + "/contents/" + path
        val g = call(cfg, "GET", base, null)
        var sha: String? = null
        if (g.code == 200) sha = JSONObject(g.text).optString("sha", "")
        else if (g.code != 404) fail(g)
        val body = JSONObject()
        body.put("message", "stats " + path)
        body.put("content", Base64.encodeToString(content.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
        if (!sha.isNullOrEmpty()) body.put("sha", sha)
        val p = call(cfg, "PUT", base, body.toString())
        if (p.code !in 200..299) fail(p)
    }

    /** Блокирующий вызов, запускать не в главном потоке. Возвращает текст статуса. */
    @Synchronized
    fun sync(ctx: Context): String {
        val cfg = Cfg.load(ctx)
        if (!configured(cfg)) return "не настроено (нужен токен GitHub)"
        val db = HistoryDb.get(ctx)
        val oMax = db.maxId("offers")
        val rMax = db.maxId("rides")
        val oDays = db.dirtyDays("offers", Cfg.syncId(ctx, "offers"))
        val rDays = db.dirtyDays("rides", Cfg.syncId(ctx, "rides"))
        val eMax = db.maxId("earnings")
        val eDays = db.dirtyDays("earnings", Cfg.syncId(ctx, "earnings"))
        if (oDays.isEmpty() && rDays.isEmpty() && eDays.isEmpty()) return "всё уже отправлено"
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val status: String = try {
            for (d in oDays) put(cfg, "offers/" + fmt.format(Date(d)) + ".csv", db.offersCsv(d, db.nextDay(d), true))
            for (d in rDays) put(cfg, "rides/" + fmt.format(Date(d)) + ".csv", db.ridesCsv(d, db.nextDay(d), true))
            Cfg.setSyncId(ctx, "offers", oMax)
            for (d in eDays) put(cfg, "earnings/" + fmt.format(Date(d)) + ".csv", db.earningsCsv(d, db.nextDay(d)))
            Cfg.setSyncId(ctx, "rides", rMax)
            Cfg.setSyncId(ctx, "earnings", eMax)
            "отправлено " + String.format(Locale.US, "%tF %<tR", Date())
        } catch (e: Exception) {
            "ошибка: " + (e.message ?: e.javaClass.simpleName)
        }
        Cfg.setSyncStatus(ctx, status)
        return status
    }
}
