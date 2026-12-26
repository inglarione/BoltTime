package com.example.bolttime

/**
 * Учёт поездок одного приложения (для Uklon и Bolt по отдельному экземпляру). Без Android, проверяется тестами.
 * Конец поездки определяется по кнопкам на экране и сверяется с балансом «за сегодня»: выросла сумма — поездка была.
 */
class RideTracker(private val src: Src, private val sink: Sink) {
    interface Sink {
        /** Возвращает id записи. */
        fun insert(r: Ride): Long
        fun update(r: Ride)
    }

    companion object {
        const val OK = "ok"
        const val CANCEL = "cancel"
        const val RESTORED = "restored"
        private const val SEC = 1000L
        private const val MIN = 60_000L
        private const val MATCH = 0.06
        /** Проехали меньше этой доли прогноза, а денег не пришло: заказ отменили. */
        private const val MIN_SHARE = 0.4
    }

    private class Seen(val offer: Offer, val result: Result, val first: Long) {
        var last = first
        var used = false
        var startedAt = 0L
    }

    class Active internal constructor(val offer: Offer, val result: Result, val t0: Long) {
        var tWait = 0L
        var tTrip = 0L
        var noneSince = 0L
        var idleSeen = false
        var backSince = 0L
        /** Перед возвратом кнопок был главный экран и новый заказ: прежний точно закончился или отменён. */
        var backSure = false
        var wazePick: Double? = null
        var wazeTrip: Double? = null
        var paid: Double? = null
        /** Последний распознанный этап (для Bolt со свёрнутой шторкой, где кнопок не видно). */
        var lastPhase: Phase = Phase.TO_PICKUP
        /** Текущая цена из экрана заказа (растёт из-за платного ожидания). */
        var livePrice: Double? = null
    }

    private class Done(var ride: Ride, val end: Long, val timedOut: Boolean)

    private val seen = ArrayList<Seen>()
    private val pending = ArrayList<Done>()
    private var prevT0 = 0L

    var active: Active? = null
        private set

    /** Подробности заказа видны на экране (его ещё не приняли). */
    fun offerSeen(o: Offer, r: Result, now: Long) {
        seen.removeAll { now - it.last > 3 * 60 * MIN }
        val s = seen.lastOrNull { it.offer.key == o.key && !(it.used && now - it.last > 2 * MIN) }
        if (s != null) {
            s.last = now
            return
        }
        seen.add(Seen(o, r, now))
    }

    private fun fresh(now: Long): Seen? {
        val s = seen.filter { !it.used }.maxByOrNull { it.last } ?: return null
        val age = now - s.last
        // Заказ «цепочкой» принимают ещё во время предыдущей поездки, поэтому ему можно быть старше.
        return if (age <= 10 * MIN || (prevT0 > 0 && s.last > prevT0 && age <= 40 * MIN)) s else null
    }

    private fun start(s: Seen, now: Long, p: Phase = Phase.TO_PICKUP): Active {
        s.used = true
        // Если экран подачи не распознали и сразу видим ожидание или поездку, подача началась при принятии,
        // то есть когда заказ последний раз был на экране.
        val accept = if (p == Phase.TO_PICKUP || p == Phase.NONE) now else Math.min(now, s.last)
        val t0 = if (s.startedAt > 0 && now - s.startedAt < 60 * MIN) s.startedAt else accept
        s.startedAt = t0
        val a = Active(s.offer, s.result, t0)
        active = a
        return a
    }

    fun onPhase(p: Phase, now: Long) {
        val a = active
        if (p == Phase.NONE) {
            if (a != null) {
                if (a.noneSince == 0L) a.noneSince = now
            }
            return
        }
        if (a == null) {
            mark(start(fresh(now) ?: return, now, p), p, now)
            return
        }
        val gap = a.noneSince > 0 && (a.idleSeen || now - a.noneSince >= 5 * SEC)
        val newer = seen.filter { !it.used && it.last > a.t0 + 5 * SEC && it.offer.key != a.offer.key && now - it.last <= 40 * MIN }.maxByOrNull { it.last }

        if (a.tTrip == 0L) {
            // Первый заказ сняли до поездки, приняли другой.
            if (gap && newer != null && now - a.noneSince > 20 * SEC && newer.last >= a.noneSince) {
                drop(a)
                mark(start(newer, now), p, now)
                return
            }
        } else if (p == Phase.WAIT) {
            val end = if (a.backSince > 0) a.backSince else if (a.noneSince > 0) a.noneSince else now
            val sure = a.backSure || (a.idleSeen && a.noneSince > 0 && newer != null && newer.last >= a.noneSince)
            if (newer != null && (sure || plausible(a, end))) {
                finish(a, end, false)
                mark(start(newer, now), p, now)
                return
            }
            // «Поездка» мелькнула раньше ожидания: это был чужой экран, начинаем отсчёт заново.
            a.tTrip = 0L
            a.tWait = now
        } else if (p == Phase.TO_PICKUP) {
            if (a.backSince == 0L && gap && newer != null) {
                a.backSince = a.noneSince
                a.backSure = a.idleSeen && newer.last >= a.noneSince
            }
            if (a.backSince > 0L && newer != null) {
                a.noneSince = 0L
                if (now - a.backSince >= MIN && (a.backSure || plausible(a, a.backSince))) {
                    val back = a.backSince
                    finish(a, back, false)
                    start(newer, back)
                }
                return
            }
        } else {
            a.backSince = 0L
            a.backSure = false
        }
        a.noneSince = 0L
        a.idleSeen = false
        mark(a, p, now)
    }

    private fun mark(a: Active, p: Phase, now: Long) {
        a.lastPhase = p
        if (p == Phase.WAIT && a.tWait == 0L && a.tTrip == 0L) a.tWait = now
        if (p == Phase.TRIP && a.tTrip == 0L) a.tTrip = now
    }

    /** Виден главный экран приложения с балансом и без активного заказа. */
    fun onIdle(now: Long) {
        val a = active ?: return
        if (a.noneSince > 0) a.idleSeen = true
    }

    fun tick(now: Long) {
        pending.removeAll { now - it.end > 40 * MIN }
        val a = active ?: return
        if (now - a.t0 > 3 * 60 * MIN) {
            drop(a)
            return
        }
        if (a.noneSince == 0L) return
        val none = now - a.noneSince
        if (a.idleSeen && none > 45 * SEC) close(a, false)
        else if (none > 25 * MIN) close(a, true)
    }

    private fun close(a: Active, timedOut: Boolean) {
        if (a.tTrip == 0L) drop(a) else finish(a, a.noneSince, timedOut)
    }

    /** Поездки не было (или её начало не удалось увидеть). Если деньги всё-таки придут, запись восстановится. */
    private fun drop(a: Active) {
        active = null
        seen.lastOrNull { it.used && it.offer.key == a.offer.key }?.used = false
    }

    private fun moveMin(a: Active, end: Long): Double {
        val wait = if (a.tWait in 1..a.tTrip) a.tTrip - a.tWait else 0L
        return (end - a.t0 - wait) / 60000.0
    }

    private fun plausible(a: Active, end: Long): Boolean = moveMin(a, end) >= MIN_SHARE * a.result.rawMoveMin

    private fun build(o: Offer, r: Result, a: Active?, t0: Long, end: Long, earned: Double?, status: String): Ride {
        val total = (end - t0) / 60000.0
        val hasWait = a != null && a.tTrip > 0L && a.tWait in 1..a.tTrip
        val good = status != CANCEL
        val ok = hasWait && status == OK
        val net = earned ?: r.net
        return Ride(
            id = 0L, ts = t0, src = src.name, from = o.from, to = o.to, net = net,
            predTotal = r.totalExact, predMoveRaw = r.rawMoveMin, predWait = r.waitMin.toDouble(), predPerHour = r.perHour,
            actMove = if (hasWait && status == OK) moveMin(a!!, end) else null,
            actWait = if (hasWait && status == OK) (a!!.tTrip - a.tWait) / 60000.0 else null,
            actTotal = total,
            actPerHour = if (good && net != null && total >= 1.0) net / (total / 60.0) else null,
            rush = r.rush, leftWarn = r.leftBankWarn,
            wazePick = a?.wazePick, wazeTrip = a?.wazeTrip, paid = a?.paid,
            fromD = o.fromDistrict, toD = o.toDistrict, earned = earned, status = status,
            predPick = r.pickupMin.toDouble(), predTrip = r.tripMin.toDouble(),
            actPick = if (ok) (a!!.tWait - t0) / 60000.0 else null,
            actTrip = if (a != null && a.tTrip > 0L && status == OK) (end - a.tTrip) / 60000.0 else null,
            stops = o.stops,
            km = (o.pickupKm ?: 0.0) + (o.tripKm ?: 0.0),
        )
    }

    private fun save(r: Ride): Ride = r.copy(id = sink.insert(r))

    private fun finish(a: Active, end: Long, timedOut: Boolean) {
        active = null
        prevT0 = a.t0
        val total = (end - a.t0) / 60000.0
        if (total > 240.0) return
        val st = if (a.paid != null || plausible(a, end)) OK else CANCEL
        pending.add(Done(save(build(a.offer, a.result, a, a.t0, end, null, st)), end, timedOut))
    }

    private fun diff(net: Double?, d: Double): Double = if (net == null || net <= 0.0) 9.0 else Math.abs(net - d) / d

    private fun settle(p: Done, d: Double, now: Long) {
        pending.remove(p)
        val r = p.ride
        val total = if (p.timedOut) (now - r.ts) / 60000.0 else r.actTotal
        val upd = r.copy(
            net = d, earned = d,
            status = if (p.timedOut || r.status == CANCEL) RESTORED else OK,
            actMove = if (p.timedOut) null else r.actMove,
            actTotal = total,
            actPerHour = if (total != null && total >= 1.0) d / (total / 60.0) else null,
        )
        p.ride = upd
        sink.update(upd)
    }

    /** Баланс «за сегодня» вырос на d гривен. */
    fun onEarned(d: Double, now: Long) {
        if (d < 1.0) return
        val a = active
        val pend = pending.minByOrNull { diff(it.ride.net, d) }
        val pd = if (pend != null) diff(pend.ride.net, d) else 9.0
        val ad = if (a != null) diff(a.result.net, d) else 9.0
        val cand = seen.filter { !it.used && now - it.last <= 100 * MIN && it.last >= prevT0 && it.last < now - MIN }
            .sortedByDescending { it.last }.minByOrNull { diff(it.result.net, d) }
        val cd = if (cand != null) diff(cand.result.net, d) else 9.0

        if (pend != null && pd <= MATCH && pd <= ad) {
            settle(pend, d, now)
            return
        }
        // Баланс увидели только после нескольких поездок подряд.
        if (pending.size > 1) {
            val real = pending.filter { it.ride.status != CANCEL && it.ride.net != null }
            if (real.size > 1 && diff(real.sumOf { it.ride.net!! }, d) <= MATCH) {
                for (p in real) settle(p, p.ride.net!!, now)
                return
            }
        }
        if (a != null) {
            val end = if (a.noneSince > 0) a.noneSince else now
            if (cand != null && cd <= MATCH && ad > MATCH && cand.last <= a.t0 + 10 * SEC) {
                // Отслеживали не тот заказ: деньги пришли за другой, который открывали перед этим.
                if (a.tTrip > 0L) {
                    active = null
                    prevT0 = a.t0
                    cand.used = true
                    save(build(cand.offer, cand.result, a, a.t0, end, d, RESTORED))
                } else {
                    restore(cand, d, now)
                }
                return
            }
            if (ad <= MATCH || (a.tTrip > 0L && plausible(a, end) && ad <= 0.5)) {
                active = null
                prevT0 = a.t0
                val st = if (a.tTrip > 0L && plausible(a, end)) OK else RESTORED
                save(build(a.offer, a.result, a, a.t0, if (st == OK) end else now, d, st))
                return
            }
        }
        if (cand != null && cd <= MATCH) {
            restore(cand, d, now)
            return
        }
        // Цена изменилась по дороге (другой адрес, доплата): отдаём деньги единственной незакрытой поездке.
        val real = pending.filter { it.ride.status != CANCEL }
        if (real.size == 1 && diff(real[0].ride.net, d) <= 0.5) settle(real[0], d, now)
        // Иначе это чаевые, бонус или компенсация: они остаются только в заработке.
    }

    private fun restore(s: Seen, d: Double, now: Long) {
        s.used = true
        val t0 = if (s.startedAt > 0L) s.startedAt else s.last
        prevT0 = t0
        save(build(s.offer, s.result, null, t0, now, d, RESTORED))
    }
}
