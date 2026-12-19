package com.example.bolttime

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

sealed class Waypoint {
    data class Coord(val lat: Double, val lng: Double) : Waypoint()
    data class Addr(val text: String) : Waypoint()
}

data class Leg(val seconds: Int, val meters: Int)

object RouteEstimator {
    private fun wp(w: Waypoint): JSONObject = when (w) {
        is Waypoint.Coord -> JSONObject().put(
            "location",
            JSONObject().put("latLng", JSONObject().put("latitude", w.lat).put("longitude", w.lng))
        )
        is Waypoint.Addr -> JSONObject().put("address", w.text)
    }

    /** Время и расстояние с учётом текущих пробок (Google Routes API). */
    suspend fun route(cfg: Config, from: Waypoint, to: Waypoint): Leg = withContext(Dispatchers.IO) {
        val body = JSONObject()
            .put("origin", wp(from))
            .put("destination", wp(to))
            .put("travelMode", "DRIVE")
            .put("routingPreference", "TRAFFIC_AWARE")
        if (cfg.region.length == 2) body.put("regionCode", cfg.region)

        val conn = URL("https://routes.googleapis.com/directions/v2:computeRoutes")
            .openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 8000
            conn.readTimeout = 10000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("X-Goog-Api-Key", cfg.apiKey)
            conn.setRequestProperty("X-Goog-FieldMask", "routes.duration,routes.distanceMeters")
            conn.outputStream.use { it.write(body.toString().toByteArray()) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val msg = runCatching { JSONObject(text).getJSONObject("error").getString("message") }
                    .getOrDefault("HTTP $code")
                error("Routes API: $msg")
            }
            val routes = JSONObject(text).optJSONArray("routes")
            if (routes == null || routes.length() == 0) error("Маршрут не найден")
            val r = routes.getJSONObject(0)
            Leg(
                r.getString("duration").removeSuffix("s").toDouble().toInt(),
                r.optInt("distanceMeters", 0)
            )
        } finally {
            conn.disconnect()
        }
    }
}
