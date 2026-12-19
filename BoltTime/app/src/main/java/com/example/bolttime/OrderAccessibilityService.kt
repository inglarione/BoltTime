package com.example.bolttime

import android.accessibilityservice.AccessibilityService
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

class OrderAccessibilityService : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var overlay: Overlay
    private var job: Job? = null
    private var hideJob: Job? = null
    private var scanPending = false
    private var lastKey = ""
    private var lastKeyTime = 0L
    private var lastDump = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        overlay = Overlay(this)
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.packageName?.toString() != BOLT_PKG) return
        if (scanPending) return
        scanPending = true
        scope.launch {
            delay(400) // даём экрану дорисоваться и не сканируем на каждый чих
            scanPending = false
            scan()
        }
    }

    private fun scan() {
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != BOLT_PKG) return
        val texts = ArrayList<String>()
        collect(root, texts)
        if (texts.isEmpty()) return

        val cfg = Cfg.load(this)
        val now = SystemClock.elapsedRealtime()
        if (cfg.debug && now - lastDump > 1000) {
            lastDump = now
            Cfg.saveDump(this, texts.joinToString("\n") { "• $it" })
        }

        val order = OrderParser.parse(texts) ?: return
        val key = order.from + "|" + order.to
        if (key == lastKey && now - lastKeyTime < 90_000) return
        lastKey = key
        lastKeyTime = now
        handle(order)
    }

    private fun collect(n: AccessibilityNodeInfo?, out: MutableList<String>) {
        if (n == null) return
        val t = n.text?.toString()?.trim().orEmpty()
        if (t.isNotEmpty()) out.add(t)
        val d = n.contentDescription?.toString()?.trim().orEmpty()
        if (d.isNotEmpty() && d != t) out.add(d)
        for (i in 0 until n.childCount) collect(n.getChild(i), out)
    }

    fun runTest(a: String, b: String) = handle(OrderParser.Order(a, b, null, null))

    private fun handle(order: OrderParser.Order) {
        job?.cancel()
        job = scope.launch {
            val cfg = Cfg.load(this@OrderAccessibilityService)
            if (cfg.apiKey.isBlank()) {
                overlay.show("Укажите API-ключ в приложении Bolt Time", Overlay.RED)
                return@launch
            }
            overlay.show("⏳ Считаю…", Overlay.GREY)
            try {
                val loc = Locator.current(this@OrderAccessibilityService)
                    ?: error("нет геолокации (разрешите «Всегда» и включите GPS)")
                val a = q(order.from, cfg.city)
                val b = q(order.to, cfg.city)
                val (toA, ab) = coroutineScope {
                    val x = async { RouteEstimator.route(cfg, Waypoint.Coord(loc.latitude, loc.longitude), Waypoint.Addr(a)) }
                    val y = async { RouteEstimator.route(cfg, Waypoint.Addr(a), Waypoint.Addr(b)) }
                    x.await() to y.await()
                }
                val total = toA.seconds + ab.seconds
                var text = "⏱ ${min(total)} мин всего\n" +
                    "🚗 ${min(toA.seconds)} до клиента + ${min(ab.seconds)} в поездке\n" +
                    "📏 ${km(toA.meters)} + ${km(ab.meters)} = ${km(toA.meters + ab.meters)} км"
                var color = Overlay.GREY
                val price = order.price
                if (price != null && total > 0) {
                    val perHour = price / (total / 3600.0)
                    text += "\n💰 ${price.roundToInt()} ${order.currency ?: ""} → ${perHour.roundToInt()}/час"
                    if (cfg.targetPerHour > 0) {
                        color = when {
                            perHour >= cfg.targetPerHour -> Overlay.GREEN
                            perHour >= cfg.targetPerHour * 0.7 -> Overlay.AMBER
                            else -> Overlay.RED
                        }
                    }
                }
                overlay.show(text, color)
                hideJob?.cancel()
                hideJob = scope.launch {
                    delay(45_000)
                    overlay.hide()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                overlay.show("⚠ ${e.message ?: "ошибка"}", Overlay.RED)
            }
        }
    }

    private fun q(addr: String, city: String) =
        if (city.isBlank() || addr.contains(city, ignoreCase = true)) addr else "$addr, $city"

    private fun min(sec: Int) = (sec + 59) / 60
    private fun km(m: Int) = String.format(Locale.US, "%.1f", m / 1000.0)

    override fun onInterrupt() {}

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        overlay.hide()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val BOLT_PKG = "ee.mtakso.driver"

        @Volatile
        var instance: OrderAccessibilityService? = null
    }
}
