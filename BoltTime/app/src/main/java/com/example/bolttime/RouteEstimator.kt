package com.example.bolttime

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

sealed class Waypoint {
    data class Coord(val lat: Double, val lng: Double) : Waypoint()
    data class Addr(val text: String) : Waypoint()
}

data class Leg(val seconds: Int, val meters: Int)

/** Маршруты и поиск адресов через TomTom (бесплатный тариф, карта не нужна). */
object RouteEstimator {
    private val cache = ConcurrentHashMap<String, Waypoint.Coord>()

    @Volatile
    private var bias: Waypoint.Coord? = null

    private fun get(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 8000
            conn.readTimeout = 10000
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val msg = runCatching { JSONObject(text).getJSONObject("detailedError").getString("message") }
                    .getOrDefault(text.take(120).ifBlank { "HTTP $code" })
                error("TomTom: $msg")
            }
            return text
        } finally {
            conn.disconnect()
        }
    }

    private fun geocode(cfg: Config, address: String): Waypoint.Coord {
        cache[address]?.let { return it }
        val q = URLEncoder.encode(address, "UTF-8").replace("+", "%20")
        val sb = StringBuilder("https://api.tomtom.com/search/2/search/$q.json?key=${cfg.apiKey}&limit=1")
        if (cfg.region.length == 2) sb.append("&countrySet=${cfg.region}")
        bias?.let {
            sb.append("&lat=${String.format(Locale.US, "%.5f", it.lat)}")
            sb.append("&lon=${String.format(Locale.US, "%.5f", it.lng)}&radius=60000")
        }
        val results = JSONObject(get(sb.toString())).optJSONArray("results")
        if (results == null || results.length() == 0) error("Адрес не найден: $address")
        val pos = results.getJSONObject(0).getJSONObject("position")
        val c = Waypoint.Coord(pos.getDouble("lat"), pos.getDouble("lon"))
        cache[address] = c
        return c
    }

    private fun resolve(cfg: Config, w: Waypoint): Waypoint.Coord = when (w) {
        is Waypoint.Coord -> w
        is Waypoint.Addr -> geocode(cfg, w.text)
    }

    /** Время и расстояние с учётом текущих пробок. */
    suspend fun route(cfg: Config, from: Waypoint, to: Waypoint): Leg {
        if (from is Waypoint.Coord) bias = from
        return withContext(Dispatchers.IO) {
            val a = resolve(cfg, from)
            val b = resolve(cfg, to)
            fun f(d: Double) = String.format(Locale.US, "%.6f", d)
            val url = "https://api.tomtom.com/routing/1/calculateRoute/" +
                "${f(a.lat)},${f(a.lng)}:${f(b.lat)},${f(b.lng)}/json" +
                "?key=${cfg.apiKey}&traffic=true&travelMode=car&routeType=fastest"
            val routes = JSONObject(get(url)).optJSONArray("routes")
            if (routes == null || routes.length() == 0) error("Маршрут не найден")
            val s = routes.getJSONObject(0).getJSONObject("summary")
            Leg(s.getInt("travelTimeInSeconds"), s.optInt("lengthInMeters", 0))
        }
    }
}
