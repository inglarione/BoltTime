package com.example.bolttime

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale

/** Вся арифметика заказа: время, комиссия, доход в час, цвет. Без Android. */
object Calc {
    /** С этой даты Uklon и Bolt берут на 10 п.п. больше. */
    val NEW_RULES: LocalDate = LocalDate.of(2027, 1, 1)

    fun isWeekend(d: LocalDateTime): Boolean =
        d.dayOfWeek == DayOfWeek.SATURDAY || d.dayOfWeek == DayOfWeek.SUNDAY

    /** Будни, 7:30-10:00 и 16:00-20:00. */
    fun isRush(d: LocalDateTime): Boolean {
        if (isWeekend(d)) return false
        val m = d.hour * 60 + d.minute
        return (m >= 450 && m < 600) || (m >= 960 && m < 1200)
    }

    /** Ночь и раннее утро: 22:00-7:00, дороги пустые. */
    fun isNight(d: LocalDateTime): Boolean = d.hour < 7 || d.hour >= 22

    /**
     * Запасная поправка, пока нет замера TomTom (первые минуты после запуска или без интернета).
     * 1.0 = базовая скорость по городу днём без пробок; ночью едем заметно быстрее (21.12: 2.8 км подачи
     * в 6 утра заняли 3 минуты, а модель с множителем не ниже 1.0 давала 6).
     */
    fun defaultTraffic(d: LocalDateTime): Double = when {
        isNight(d) -> 0.75
        isWeekend(d) -> 0.95
        isRush(d) -> 1.6
        else -> 1.15
    }

    /** Средняя скорость по городу без пробок, км/ч: короткие поездки медленнее. */
    fun freeSpeedKmh(km: Double): Double = 24.0 + 14.0 * (1.0 - Math.exp(-km / 5.0))

    fun quickMin(km: Double, factor: Double): Double = km / freeSpeedKmh(km) * 60.0 * factor

    /** Быстрая оценка без запросов в интернет: по километрам из самого приложения. */
    fun quickLegs(o: Offer, factor: Double): Legs? {
        val trip = o.tripKm ?: return null
        val pick = o.pickupKm ?: 2.5
        val f = if (factor < 0.5) 0.5 else factor
        val pm = quickMin(pick, f)
        val tm = quickMin(trip, f)
        val delay = Math.max(0.0, pm + tm - quickMin(pick, 1.0) - quickMin(trip, 1.0))
        return Legs(pm, tm, pick, trip, delay, false)
    }

    fun commissionPct(o: Offer, now: LocalDateTime, p: Params): Double {
        if (!o.priceGross) return 0.0
        val base = when (o.cash) {
            true -> p.commCash
            false -> p.commCard
            null -> (p.commCash + p.commCard) / 2.0
        }
        val extra = if (!now.toLocalDate().isBefore(NEW_RULES)) p.commExtra else 0.0
        return base + extra
    }

    fun net(o: Offer, now: LocalDateTime, p: Params): Double? {
        val pr = o.price ?: return null
        return pr * (1.0 - commissionPct(o, now, p) / 100.0)
    }

    fun evaluate(
        o: Offer,
        legs: Legs,
        now: LocalDateTime,
        leftDrop: Boolean,
        homeMode: Boolean,
        p: Params,
    ): Result {
        val weekend = isWeekend(now)
        val rush = isRush(now)
        val rawMove = legs.pickupMin + legs.tripMin
        val pick = legs.pickupMin * p.calib
        val trip = legs.tripMin * p.calib
        val total = pick + trip + p.waitMin + p.overheadMin
        val netPrice = net(o, now, p)
        val perHour: Double? = if (netPrice != null && total > 0.0) netPrice / (total / 60.0) else null
        val warn = p.leftBankWarn && leftDrop && !homeMode && !weekend
        val level: Level = if (perHour == null) {
            Level.GREY
        } else if (weekend && p.weekendNoRed) {
            if (perHour >= p.greenFrom) Level.GREEN else if (perHour >= p.redBelow) Level.YELLOW else Level.GREY
        } else if (warn) {
            Level.RED
        } else if (perHour < p.redBelow) {
            Level.RED
        } else if (perHour < p.greenFrom) {
            Level.YELLOW
        } else {
            Level.GREEN
        }
        val pi = Math.round(pick).toInt()
        val wi = Math.round(p.waitMin).toInt()
        val ti = Math.round(trip).toInt()
        val oi = Math.round(p.overheadMin).toInt()
        return Result(
            totalMin = pi + wi + ti + oi,
            pickupMin = pi,
            waitMin = wi,
            tripMin = ti,
            overheadMin = oi,
            net = netPrice,
            perHour = perHour,
            level = level,
            pickupKm = legs.pickupKm,
            tripKm = legs.tripKm,
            delayMin = Math.round(legs.delayMin * p.calib).toInt(),
            exact = legs.exact,
            rush = rush,
            weekend = weekend,
            leftBankWarn = warn,
            leftDrop = leftDrop,
            rawMoveMin = rawMove,
            totalExact = total,
            commissionPct = commissionPct(o, now, p),
        )
    }
}

/** Текст для плашки. */
object Format {
    private fun km(v: Double): String = String.format(Locale.US, "%.1f", v)

    fun headline(r: Result): String {
        val ph = r.perHour
        return if (ph != null) Math.round(ph).toString() + " ₴/час" else r.totalMin.toString() + " мин"
    }

    fun chip(r: Result): String {
        val ph = r.perHour
        return if (ph != null) Math.round(ph).toString() + " ₴/ч · " + r.totalMin + " м" else r.totalMin.toString() + " мин"
    }

    fun lines(r: Result, o: Offer, cityTraffic: Double?, homeMode: Boolean): List<String> {
        val out = ArrayList<String>()
        out.add("⏱ " + r.totalMin + " мин всего" + (if (r.rush) " · час пик" else ""))
        out.add(
            "🚗 " + r.pickupMin + " подача + " + r.waitMin + " ждать + " + r.tripMin + " поездка" +
                (if (r.overheadMin > 0) " + " + r.overheadMin else "")
        )
        var km = "📏 " + km(r.pickupKm) + " + " + km(r.tripKm) + " км"
        if (r.delayMin >= 3) km += "  🚦 +" + r.delayMin + " мин пробки"
        if (!r.exact) km += "  (оценка по км)"
        out.add(km)
        val net = r.net
        val price = o.price
        if (net != null && price != null) {
            if (o.priceGross) {
                out.add("💰 " + Math.round(price) + " → " + Math.round(net) + " ₴ чистыми (−" + Math.round(r.commissionPct) + "%)")
            } else {
                out.add("💰 " + Math.round(net) + " ₴ чистыми")
            }
        }
        if (r.leftBankWarn) {
            out.add("⚠ левый берег. Едете домой? Зажмите плашку")
        } else if (homeMode && r.leftDrop) {
            out.add("🏠 режим «домой»")
        }
        if (cityTraffic != null && cityTraffic >= 1.35) {
            out.add("🚦 по городу пробки ×" + String.format(Locale.US, "%.1f", cityTraffic))
        }
        return out
    }
}
