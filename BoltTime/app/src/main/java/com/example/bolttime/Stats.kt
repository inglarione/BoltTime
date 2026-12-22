package com.example.bolttime

import java.util.Locale

/** Статистика по истории и автокалибровка. Без Android. */
object Stats {
    fun median(v: List<Double>): Double? {
        if (v.isEmpty()) return null
        val s = v.sorted()
        val n = s.size
        return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2.0
    }

    /** Во сколько раз реальная дорога (подача + поездка) дольше расчётной. Нужно минимум 8 заказов. */
    fun calibFactor(rides: List<Ride>): Double {
        val ratios = ArrayList<Double>()
        for (r in rides) {
            val a = r.actMove
            if (!r.counted || r.stops > 0) continue
            if (a == null || r.predMoveRaw <= 1.0 || a < 2.0 || a > 150.0) continue
            val k = a / r.predMoveRaw
            // Явно сломанные записи (склеенные заказы, неузнанный экран) не берём.
            if (k < 0.35 || k > 2.5) continue
            ratios.add(k)
        }
        if (ratios.size < 5) return 1.0
        val m = median(ratios) ?: return 1.0
        return if (m < 0.8) 0.8 else if (m > 1.8) 1.8 else m
    }

    /** Реальное ожидание пассажира, мин. Нужно минимум 8 замеров. */
    fun waitMedian(rides: List<Ride>): Double? {
        val w = ArrayList<Double>()
        for (r in rides) {
            val a = r.actWait
            if (!r.counted || r.stops > 0) continue
            if (a != null && a >= 0.0 && a <= 20.0) w.add(a)
        }
        if (w.size < 5) return null
        return median(w)
    }

    fun summary(rides: List<Ride>): String {
        val done = rides.filter { it.actTotal != null && it.counted }
        val sb = StringBuilder()
        sb.append("Записано заказов: ").append(rides.size).append(", с фактом: ").append(done.size)
        val cancelled = rides.count { it.status == RideTracker.CANCEL }
        if (cancelled > 0) sb.append(", отменено: ").append(cancelled)
        val restored = rides.count { it.status == RideTracker.RESTORED }
        if (restored > 0) sb.append(", восстановлено по балансу: ").append(restored)
        sb.append("\n")
        if (done.isEmpty()) {
            sb.append("Пока нет завершённых поездок. Они записываются, когда вы принимаете заказ, оценённый приложением, и довозите пассажира.\n")
            return sb.toString()
        }
        val cal = calibFactor(rides)
        val ratios = ArrayList<Double>()
        for (r in done) {
            val a = r.actMove
            if (a != null && r.predMoveRaw > 1.0) ratios.add(a / r.predMoveRaw)
        }
        val mr = median(ratios)
        if (mr != null) {
            sb.append("Дорога в реальности / расчёт: ×").append(String.format(Locale.US, "%.2f", mr))
            sb.append(if (done.size >= 8) " (применяется)" else " (применится после 8 заказов)").append("\n")
        }
        val wm = waitMedian(rides)
        if (wm != null) sb.append("Ожидание пассажира (медиана): ").append(String.format(Locale.US, "%.1f", wm)).append(" мин\n")
        val perH = done.mapNotNull { it.actPerHour }
        val mp = median(perH)
        if (mp != null) sb.append("Реальный доход в час (медиана): ").append(Math.round(mp)).append(" ₴\n")
        val errs = ArrayList<Double>()
        for (r in done) {
            val a = r.actTotal
            if (a != null) errs.add(Math.abs(a - r.predTotal))
        }
        val me = median(errs)
        if (me != null) sb.append("Типичная ошибка прогноза: ").append(String.format(Locale.US, "%.1f", me)).append(" мин\n")
        val rushRides = done.filter { it.rush }.mapNotNull { it.actPerHour }
        val calmRides = done.filter { !it.rush }.mapNotNull { it.actPerHour }
        val mr1 = median(rushRides)
        val mr2 = median(calmRides)
        if (mr1 != null && mr2 != null) {
            sb.append("Час пик: ").append(Math.round(mr1)).append(" ₴/ч, вне пика: ").append(Math.round(mr2)).append(" ₴/ч\n")
        }
        if (cal != 1.0) sb.append("Поправка времени сейчас: ×").append(String.format(Locale.US, "%.2f", cal)).append("\n")
        return sb.toString()
    }
}
