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

    /** Грубая поправка на пробки, пока нет данных от зондов. */
    fun defaultTraffic(d: LocalDateTime): Double = when {
        d.hour < 7 || d.hour >= 22 -> 0.8
        isWeekend(d) -> 0.95
        isRush(d) -> 1.9
        else -> 1.25
    }

    /** Средняя скорость по городу без пробок, км/ч: короткие поездки медленнее. */
    fun freeSpeedKmh(km: Double): Double = 26.0 + 26.0 * (1.0 - Math.exp(-km / 6.0))

    fun quickMin(km: Double, factor: Double): Double = km / freeSpeedKmh(km) * 60.0 * factor

    /** Быстрая оценка без запросов в интернет: по километрам из самого приложения. */
    const val STOP_MIN = 3.0

    fun quickLegs(o: Offer, factor: Double): Legs? {
        val trip = o.tripKm ?: return null
        val pick = o.pickupKm ?: 2.5
        val f = if (factor < 0.4) 0.4 else factor
        val pm = quickMin(pick, f)
        // Длинные поездки идут в основном по трассе и проспектам, городские пробки влияют меньше.
        val ft = if (trip > 15.0) 1.0 + (f - 1.0) * Math.max(0.4, 15.0 / trip) else f
        val tm = quickMin(trip, ft)
        val delay = pm + tm - quickMin(pick, 1.0) - quickMin(trip, 1.0)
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
        // На каждой промежуточной остановке закладываем 3 минуты: пассажир выходит, возвращается.
        val stopMin = o.stops * STOP_MIN
        val total = pick + trip + p.waitMin + p.overheadMin + stopMin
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
        val oi = Math.round(p.overheadMin + stopMin).toInt()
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
/** Подсказки на плашке: нужная цена, смена, скорый час пик. Без Android, чтобы проверять тестами. */
object Hints {
    /** Сколько должен стоить заказ (в тех же деньгах, что показывает приложение), чтобы выйти на target ₴/ч. */
    fun needPrice(r: Result, target: Double): Double? {
        if (r.totalExact <= 0.0 || target <= 0.0) return null
        val net = target * r.totalExact / 60.0
        val k = 1.0 - r.commissionPct / 100.0
        if (k <= 0.05) return null
        return Math.ceil(net / k / 10.0) * 10.0
    }

    fun needLine(r: Result, offerPrice: Double?, target: Double): String? {
        if (r.level == Level.GREEN) return null
        val need = needPrice(r, target) ?: return null
        val now = if (offerPrice != null) " (сейчас " + Math.round(offerPrice) + ")" else ""
        return "🎯 для " + Math.round(target) + " ₴/ч нужно от " + Math.round(need) + " ₴" + now
    }

    /** Минут до начала часа пик (будни, 7:30 и 16:00), если осталось 0..25 минут. */
    fun minutesToRush(d: LocalDateTime): Int? {
        if (Calc.isWeekend(d) || Calc.isRush(d)) return null
        val m = d.hour * 60 + d.minute
        for (start in intArrayOf(7 * 60 + 30, 16 * 60)) {
            val left = start - m
            if (left in 1..25) return left
        }
        return null
    }

    fun shiftLine(startMs: Long, nowMs: Long, earned: Double): String? {
        val min = (nowMs - startMs) / 60000.0
        if (min < 20 || earned <= 0.0) return null
        val h = (min / 60).toInt()
        val mm = (min % 60).toInt()
        return "📊 смена " + h + " ч " + mm + " мин · " + Math.round(earned) + " ₴ · " + Math.round(earned / (min / 60.0)) + " ₴/ч"
    }
}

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
        if (o.stops > 0) out.add("⚠ " + (o.stops + 2) + " точки: ожидание на остановке обычно не оплачивается")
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
