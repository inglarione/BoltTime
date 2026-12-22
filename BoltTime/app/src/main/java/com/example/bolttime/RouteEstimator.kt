package com.example.bolttime

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class Coord(val lat: Double, val lng: Double)

/** liveSec — время с учётом пробок сейчас, freeSec — без пробок. */
data class Leg(val liveSec: Int, val freeSec: Int, val meters: Int)

/** Адреса и маршруты через TomTom (бесплатный тариф, карта не нужна). */
object RouteEstimator {
    /** Берём с запасом ниже бесплатного дневного лимита. */
    const val DAILY_LIMIT = 2200

    private val cache = ConcurrentHashMap<String, Coord>()

    fun quotaOk(ctx: Context, need: Int): Boolean = Cfg.quotaToday(ctx) + need <= DAILY_LIMIT

    private fun httpGet(ctx: Context, url: String): String {
        Cfg.quotaAdd(ctx, 1)
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 8000
            conn.readTimeout = 10000
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val msg = try {
                    JSONObject(text).getJSONObject("detailedError").getString("message")
                } catch (e: Exception) {
                    if (text.isBlank()) "HTTP $code" else text.take(100)
                }
                throw IllegalStateException("TomTom: $msg")
            }
            return text
        } finally {
            conn.disconnect()
        }
    }

    private fun f5(v: Double): String = String.format(Locale.US, "%.5f", v)
    private fun f6(v: Double): String = String.format(Locale.US, "%.6f", v)

    /** Координаты адреса. null, если адрес не найден. */
    suspend fun geocode(ctx: Context, cfg: Config, raw: String, bias: Coord?): Coord? = withContext(Dispatchers.IO) {
        for (q in AddrNorm.candidates(raw, cfg.city)) {
            val cached = cache[q]
            if (cached != null) return@withContext cached
            val enc = URLEncoder.encode(q, "UTF-8").replace("+", "%20")
            val sb = StringBuilder("https://api.tomtom.com/search/2/search/$enc.json?key=${cfg.apiKey}&limit=1")
            if (cfg.region.length == 2) sb.append("&countrySet=${cfg.region}")
            if (bias != null) sb.append("&lat=${f5(bias.lat)}&lon=${f5(bias.lng)}&radius=60000")
            val results = JSONObject(httpGet(ctx, sb.toString())).optJSONArray("results")
            if (results != null && results.length() > 0) {
                val pos = results.getJSONObject(0).getJSONObject("position")
                val c = Coord(pos.getDouble("lat"), pos.getDouble("lon"))
                cache[q] = c
                return@withContext c
            }
        }
        null
    }

    /** Маршрут между двумя точками: время с пробками, без пробок и длина. */
    suspend fun route(ctx: Context, cfg: Config, a: Coord, b: Coord, via: List<Coord> = emptyList()): Leg = withContext(Dispatchers.IO) {
        // A → остановки по порядку → B: TomTom считает весь путь через все точки.
        val pts = (listOf(a) + via + listOf(b)).joinToString(":") { "${f6(it.lat)},${f6(it.lng)}" }
        val url = "https://api.tomtom.com/routing/1/calculateRoute/" +
            "$pts/json" +
            "?key=${cfg.apiKey}&traffic=true&travelMode=car&routeType=fastest&computeTravelTimeFor=all"
        val routes = JSONObject(httpGet(ctx, url)).optJSONArray("routes")
        if (routes == null || routes.length() == 0) throw IllegalStateException("Маршрут не найден")
        val s = routes.getJSONObject(0).getJSONObject("summary")
        val live = s.getInt("travelTimeInSeconds")
        val free = s.optInt("noTrafficTravelTimeInSeconds", live)
        Leg(live, if (free > 0) free else live, s.optInt("lengthInMeters", 0))
    }
}
