package com.example.bolttime

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Раз в 10 минут проезжает «виртуально» по главным маршрутам правого берега и сравнивает время в пробках
 * с временем на пустой дороге. Получается индекс пробок по городу. Он нужен для быстрой оценки заказов
 * в списке Uklon, где точный маршрут по каждой карточке считать слишком дорого.
 */
class TrafficMonitor(
    private val ctx: Context,
    private val scope: CoroutineScope,
    private val userActive: () -> Boolean,
) {
    @Volatile var index: Double? = null
    @Volatile var updatedAt: Long = 0L
    @Volatile var note: String = "ещё не измерялось"

    private var job: Job? = null

    private class Probe(val name: String, val a: Coord, val b: Coord)

    private val probes: List<Probe> = listOf(
        Probe("Оболонь - Майдан", Coord(50.5013, 30.4981), Coord(50.4501, 30.5234)),
        Probe("Шулявская - Майдан", Coord(50.4556, 30.4455), Coord(50.4501, 30.5234)),
        Probe("Вокзальная - Лыбидская", Coord(50.4411, 30.4880), Coord(50.4264, 30.5217)),
        Probe("Демиевская - Майдан", Coord(50.4044, 30.5169), Coord(50.4501, 30.5234)),
        Probe("Сырец - Лукьяновская", Coord(50.4763, 30.4311), Coord(50.4627, 30.4817)),
        Probe("Выдубичи - Майдан", Coord(50.4122, 30.5614), Coord(50.4501, 30.5234)),
        Probe("Голосеевская - Лыбидская", Coord(50.3943, 30.5330), Coord(50.4264, 30.5217)),
        Probe("Лукьяновская - Майдан", Coord(50.4627, 30.4817), Coord(50.4501, 30.5234)),
    )

    /** Индекс пробок, если он свежий (не старше 25 минут). */
    fun cityIndex(): Double? {
        val i = index ?: return null
        return if (System.currentTimeMillis() - updatedAt < 25 * 60_000L) i else null
    }

    fun start() {
        if (job != null) return
        job = scope.launch(Dispatchers.IO) {
            while (true) {
                try {
                    tick()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    note = "ошибка: " + (e.message ?: "?")
                }
                delay(30_000L)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    private suspend fun tick() {
        val cfg = Cfg.load(ctx)
        if (!cfg.probes || cfg.apiKey.isBlank()) return
        if (!userActive()) return
        if (System.currentTimeMillis() - updatedAt < 10 * 60_000L) return
        if (!RouteEstimator.quotaOk(ctx, probes.size + 400)) {
            note = "лимит запросов на сегодня почти исчерпан"
            return
        }
        val ratios = ArrayList<Double>()
        for (p in probes) {
            try {
                val leg = RouteEstimator.route(ctx, cfg, p.a, p.b)
                // Сравниваем живое время TomTom с нашей базовой моделью по тем же километрам:
                // ночью выходит меньше 1 (едем быстрее модели), в пробки больше 1.
                val km = leg.meters / 1000.0
                val base = Calc.quickMin(km, 1.0)
                if (km > 0.5 && base > 0.0) ratios.add(leg.liveSec / 60.0 / base)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                note = "ошибка: " + (e.message ?: "?")
            }
        }
        if (ratios.size >= 3) {
            val m = Stats.median(ratios) ?: return
            index = if (m < 0.5) 0.5 else if (m > 3.0) 3.0 else m
            updatedAt = System.currentTimeMillis()
            note = "маршрутов " + ratios.size + ", медиана ×" + String.format(Locale.US, "%.2f", index)
        }
    }
}
