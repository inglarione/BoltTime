package com.example.bolttime

import android.content.Context

data class Config(
    val apiKey: String,
    val city: String,
    val region: String,
    val targetPerHour: Double,
    val debug: Boolean,
)

object Cfg {
    private fun sp(c: Context) = c.getSharedPreferences("cfg", Context.MODE_PRIVATE)

    fun load(c: Context): Config {
        val p = sp(c)
        return Config(
            apiKey = p.getString("apiKey", "") ?: "",
            city = p.getString("city", "") ?: "",
            region = p.getString("region", "") ?: "",
            targetPerHour = (p.getString("target", "") ?: "").replace(',', '.').toDoubleOrNull() ?: 0.0,
            debug = p.getBoolean("debug", false),
        )
    }

    fun save(c: Context, apiKey: String, city: String, region: String, target: String, debug: Boolean) {
        sp(c).edit()
            .putString("apiKey", apiKey.trim())
            .putString("city", city.trim())
            .putString("region", region.trim().uppercase())
            .putString("target", target.trim())
            .putBoolean("debug", debug)
            .apply()
    }

    fun saveDump(c: Context, s: String) {
        sp(c).edit().putString("dump", s).apply()
    }

    fun dump(c: Context): String = sp(c).getString("dump", "") ?: ""
}
