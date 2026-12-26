package com.example.bolttime

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.time.LocalDateTime
import java.util.Locale

/**
 * Читает экраны Bolt Driver и Uklon Driver (в том числе когда они рядом в разделённом экране),
 * считает реальное время заказа и доход в час, рисует плашку и метки. Ничего не нажимает.
 */
class OrderAccessibilityService : AccessibilityService() {

    companion object {
        const val BOLT_PKG = "ee.mtakso.driver"
        const val WAZE_PKG = "com.waze"

        @Volatile
        var instance: OrderAccessibilityService? = null
    }

    private class CachedLegs(val legs: Legs, val leftDrop: Boolean)

    private var lastWazeEta: WazeParser.Eta? = null
    private var lastWazeAt = 0L
    private var lastGpsBadAt = 0L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var hud: Hud
    private lateinit var traffic: TrafficMonitor

    private var scanPending = false
    private var lastScrollAt = 0L
    private var watched: Set<String> = setOf(BOLT_PKG)
    private var uklonPkgs: Set<String> = emptySet()
    private var lastPkgLookup = 0L
    private var lastWatchedSeen = 0L

    private val shownKeys = HashMap<Src, String>()
    private val hiddenKeys = HashMap<Src, String>()

    private val legsCache = HashMap<String, CachedLegs>()
    /** Тот же заказ в списке и в карточке: адреса в списке обрезаны, поэтому сверяем по цене, км и секторам. */
    private val legsAlt = HashMap<String, CachedLegs>()
    private fun altKey(o: Offer): String =
        o.src.name + "|" + Math.round(o.price ?: 0.0) + "|" + Math.round((o.tripKm ?: 0.0) * 10) + "|" + (o.toDistrict ?: "")
    private val inflight = HashSet<String>()
    private val failedAt = HashMap<String, Long>()

    private var calibCalib = 1.0
    private var calibWait = 6.0
    private var calibAt = 0L

    private val loggedAt = HashMap<String, Long>()
    private val soundedKeys = HashSet<String>()
    @Volatile private var syncing = false
    private var lastSyncTry = 0L
    private val sink = object : RideTracker.Sink {
        override fun insert(r: Ride): Long {
            if (r.status != RideTracker.CANCEL) {
                try { Cfg.addShiftRide(this@OrderAccessibilityService, r.km ?: 0.0) } catch (e: Exception) {}
            }
            var id = 0L
            try {
                id = HistoryDb.get(this@OrderAccessibilityService).insert(r)
            } catch (e: Exception) {
                lastError = "история: " + (e.message ?: "?")
            }
            calibAt = 0L
            lastSyncTry = 0L
            return id
        }

        override fun update(r: Ride) {
            try {
                HistoryDb.get(this@OrderAccessibilityService).update(r)
                // запись уже могла уйти на GitHub: пусть день отправится ещё раз
                val ctx = this@OrderAccessibilityService
                if (Cfg.syncId(ctx, "rides") >= r.id) Cfg.setSyncId(ctx, "rides", r.id - 1)
            } catch (e: Exception) {
                lastError = "история: " + (e.message ?: "?")
            }
            calibAt = 0L
            lastSyncTry = 0L
        }
    }
    private val trackers = mapOf(Src.BOLT to RideTracker(Src.BOLT, sink), Src.UKLON to RideTracker(Src.UKLON, sink))
    private fun tracker(src: Src): RideTracker = trackers.getValue(src)

    private var testOffer: Offer? = null
    private var testUntil = 0L

    private val dumpHash = HashMap<String, Int>()
    private val dumpAt = HashMap<String, Long>()

    @Volatile var lastError: String = ""
    @Volatile var lastScan: String = "ещё не сканировали"

    // ------------------------------------------------------------------ жизненный цикл

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        hud = Hud(this, { src -> onPanelTap(src) }, { onPanelLong() })
        traffic = TrafficMonitor(this, scope) { System.currentTimeMillis() - lastWatchedSeen < 3 * 60_000L }
        traffic.start()
        // после обновления заново отправляем поездки: в них исправлены старые ошибки
        if (Cfg.once(this, "resend_220")) Cfg.setSyncId(this, "rides", 0L)
        Cfg.fixShiftStart(this, System.currentTimeMillis())
        refreshPackages(true)
        handler.postDelayed(tickRunnable, 10_000L)
        scheduleScan(300L)
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        shutdown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        shutdown()
        super.onDestroy()
    }

    private fun shutdown() {
        handler.removeCallbacksAndMessages(null)
        if (::traffic.isInitialized) traffic.stop()
        if (::hud.isInitialized) hud.hideAll()
        scope.cancel()
        instance = null
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            try {
                tick()
            } catch (e: Exception) {
                lastError = "tick: " + (e.message ?: e.javaClass.simpleName)
            }
            handler.postDelayed(this, 10_000L)
        }
    }

    private fun tick() {
        val now = System.currentTimeMillis()
        refreshPackages(false)
        for (t in trackers.values) t.tick(now)
        if (now - lastSyncTry > 20 * 60_000L) maybeSync()
        if (legsCache.size > 150) legsCache.clear()
        if (legsAlt.size > 150) legsAlt.clear()
        if (failedAt.size > 150) failedAt.clear()
        scheduleScan(0L)
    }

    private fun maybeSync() {
        if (syncing) return
        val cfg = Cfg.load(this)
        if (!Uploader.configured(cfg)) return
        syncing = true
        lastSyncTry = System.currentTimeMillis()
        scope.launch(Dispatchers.IO) {
            try {
                Uploader.sync(this@OrderAccessibilityService)
            } catch (e: Exception) {
                lastError = "отправка: " + (e.message ?: "?")
            } finally {
                syncing = false
            }
        }
    }

    private fun beep() {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 100)
            tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 700)
            handler.postDelayed({ try { tg.release() } catch (e: Exception) {} }, 1200L)
        } catch (e: Exception) {
            lastError = "звук: " + (e.message ?: "?")
        }
    }

    // ------------------------------------------------------------------ какие приложения слушаем

    private fun findUklon(cfg: Config): Set<String> {
        if (cfg.uklonPkg.isNotBlank()) return setOf(cfg.uklonPkg)
        val found = LinkedHashSet<String>()
        try {
            val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            @Suppress("DEPRECATION")
            val list = packageManager.queryIntentActivities(i, 0)
            for (ri in list) {
                val pkg = ri.activityInfo.packageName
                if (pkg == packageName) continue
                val label = ri.loadLabel(packageManager).toString().lowercase()
                if (label.contains("uklon") || label.contains("уклон")) found.add(pkg)
            }
        } catch (e: Exception) {
            lastError = "поиск Uklon: " + (e.message ?: "?")
        }
        return found
    }

    private fun refreshPackages(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && uklonPkgs.isNotEmpty() && now - lastPkgLookup < 10 * 60_000L) return
        if (!force && uklonPkgs.isEmpty() && now - lastPkgLookup < 60_000L) return
        lastPkgLookup = now
        val cfg = Cfg.load(this)
        val found = findUklon(cfg)
        val all = LinkedHashSet<String>()
        all.add(BOLT_PKG)
        all.add(WAZE_PKG)
        all.addAll(found)
        if (all != watched || force) {
            watched = all
            uklonPkgs = found
            try {
                val info = serviceInfo
                if (info != null) {
                    info.packageNames = all.toTypedArray()
                    serviceInfo = info
                }
            } catch (e: Exception) {
                lastError = "packageNames: " + (e.message ?: "?")
            }
        }
    }

    // ------------------------------------------------------------------ события

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || !::hud.isInitialized) return
        val pkg = event.packageName?.toString()
        if (pkg != null && pkg == packageName) return
        if (pkg != null && pkg !in watched && event.eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED) return
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
            // пока список едет, метки были бы на старых местах: прячем и покажем, когда остановится
            lastScrollAt = System.currentTimeMillis()
            hud.clearChips()
            scheduleScan(450L)
            return
        }
        scheduleScan(250L)
    }

    private fun scheduleScan(delay: Long) {
        if (scanPending) return
        scanPending = true
        handler.postDelayed({
            scanPending = false
            try {
                scan()
            } catch (e: Exception) {
                lastError = "scan: " + (e.message ?: e.javaClass.simpleName)
            }
        }, delay)
    }

    // ------------------------------------------------------------------ чтение экрана

    private fun collect(root: AccessibilityNodeInfo): List<Node> {
        val out = ArrayList<Node>()
        val r = Rect()
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 40 || out.size > 700) return
            if (n.isVisibleToUser) {
                val t = (n.text ?: n.contentDescription)?.toString()?.trim()
                if (!t.isNullOrEmpty()) {
                    n.getBoundsInScreen(r)
                    if (r.width() > 0 && r.height() > 0) out.add(Node(t, r.left, r.top, r.right, r.bottom))
                }
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        walk(root, 0)
        return out
    }

    private class Screen(val nodes: List<Node>, val win: IntArray)

    private fun scan() {
        val cfg = Cfg.load(this)
        var bolt: Screen? = null
        var uklon: Screen? = null

        val wins = try { windows } catch (e: Exception) { emptyList<android.view.accessibility.AccessibilityWindowInfo>() }
        val rect = Rect()
        for (w in wins) {
            val root = w.root ?: continue
            val pkg = root.packageName?.toString() ?: continue
            if (pkg == WAZE_PKG) {
                w.getBoundsInScreen(rect)
                val wz = Screen(collect(root), intArrayOf(rect.left, rect.top, rect.right, rect.bottom))
                noteWaze(wz, cfg)
                continue
            }
            if (pkg != BOLT_PKG && pkg !in uklonPkgs) continue
            w.getBoundsInScreen(rect)
            val s = Screen(collect(root), intArrayOf(rect.left, rect.top, rect.right, rect.bottom))
            if (pkg == BOLT_PKG) bolt = s else uklon = s
        }
        if (wins.isEmpty()) {
            val root = rootInActiveWindow
            val pkg = root?.packageName?.toString()
            if (root != null && pkg != null) {
                val dm = resources.displayMetrics
                val s = Screen(collect(root), intArrayOf(0, 0, dm.widthPixels, dm.heightPixels))
                if (pkg == BOLT_PKG) bolt = s else if (pkg in uklonPkgs) uklon = s
            }
        }

        val now = System.currentTimeMillis()
        if (bolt != null || uklon != null) {
            lastWatchedSeen = now
            Cfg.shiftStart(this, now)
        }

        var focusB: Offer? = null
        var focusU: Offer? = null
        var cards: List<ListCard> = emptyList()
        var uklonWin: IntArray? = null
        val sb = StringBuilder()

        if (bolt != null) {
            val offer = BoltParser.parse(bolt.nodes)
            var phase = PhaseDetector.bolt(bolt.nodes)
            // Шторка свёрнута, кнопок не видно: этап тот же, что был; если заказа ещё нет — едем к пассажиру.
            if (phase == Phase.NONE && PhaseDetector.boltInRide(bolt.nodes)) {
                phase = tracker(Src.BOLT).active?.lastPhase ?: Phase.TO_PICKUP
            }
            sb.append("Bolt: ").append(bolt.nodes.size).append(" текстов, ")
                .append(if (offer != null) "заказ найден" else "заказа нет").append(", этап ").append(phase).append("\n")
            if (offer != null) focusB = offer
            tracker(Src.BOLT).onPhase(phase, now)
            EarningsParser.bolt(bolt.nodes)?.let {
                if (phase == Phase.NONE && offer == null) tracker(Src.BOLT).onIdle(now)
                noteEarning(Src.BOLT, it, null, now)
            }
            // В Bolt включён «домой» -> и у нас режим «домой»: заказы на левый берег не помечаются.
            if (BoltFlags.home(bolt.nodes)) Cfg.extendHome(this, 20 * 60_000L)
            BoltIncome.parse(bolt.nodes)?.let { p -> tracker(Src.BOLT).active?.paid = p }
            if (BoltFlags.gpsBad(bolt.nodes) && now - lastGpsBadAt > 5 * 60_000L) {
                try { HistoryDb.get(this).insertEarning(now, "GPS_BAD", 0.0, null) } catch (e: Exception) {}
            }
            if (BoltFlags.gpsBad(bolt.nodes)) lastGpsBadAt = now
            if (cfg.debug) {
                val slot = if (offer != null) "bolt_offer" else if (phase != Phase.NONE) "bolt_active_$phase" else "bolt_other"
                dump(slot, "ee.mtakso.driver", bolt)
            }
        }
        if (uklon != null) {
            val detail = UklonParser.parseDetail(uklon.nodes)
            val phase = PhaseDetector.uklon(uklon.nodes)
            if (detail != null) {
                focusU = detail
            } else if (phase == Phase.NONE) {
                cards = UklonParser.parseList(uklon.nodes, uklon.win)
                uklonWin = uklon.win
            }
            sb.append("Uklon: ").append(uklon.nodes.size).append(" текстов, ")
                .append(if (detail != null) "заказ найден" else "карточек: " + cards.size).append(", этап ").append(phase).append("\n")
            tracker(Src.UKLON).onPhase(phase, now)
            if (phase != Phase.NONE) {
                Parse.findPrice(Parse.mergeUnits(uklon.nodes))?.let { ph -> tracker(Src.UKLON).active?.livePrice = ph.value }
            }
            PaidParser.uklon(uklon.nodes)?.let { p -> tracker(Src.UKLON).active?.paid = p }
            EarningsParser.uklon(uklon.nodes, uklon.win)?.let {
                if (phase == Phase.NONE && detail == null) tracker(Src.UKLON).onIdle(now)
                noteEarning(Src.UKLON, it, EarningsParser.uklonPromo(uklon.nodes), now)
            }
            if (cfg.debug) {
                val slot = if (detail != null) "uklon_detail" else if (phase != Phase.NONE) "uklon_active_$phase"
                else if (cards.isNotEmpty()) "uklon_list" else "uklon_other"
                dump(slot, uklonPkgs.firstOrNull() ?: "uklon", uklon)
            }
        }
        if (bolt == null && uklon == null) sb.append("ни Bolt, ни Uklon на экране нет\n")
        lastScan = sb.toString().trim()

        if (focusB == null && testOffer != null && now < testUntil) focusB = testOffer

        val dm = resources.displayMetrics
        val full = intArrayOf(0, 0, dm.widthPixels, dm.heightPixels)
        renderPanel(cfg, Src.BOLT, focusB, bolt?.win ?: full)
        renderPanel(cfg, Src.UKLON, focusU, uklon?.win ?: full)
        renderChips(cfg, if (focusU == null) cards else emptyList(), uklonWin)
    }

    /**
     * Время Waze до точки. Сравнивается с километрами заказа, поэтому чужой маршрут или сбой GPS (РЭБ: Waze
     * показывает ерунду) не попадёт в статистику. Время поездки всё равно меряется по кнопкам Uklon/Bolt, без GPS.
     */
    private fun noteWaze(s: Screen, cfg: Config) {
        val eta = WazeParser.eta(s.nodes, s.win)
        if (cfg.debug) dump("waze", WAZE_PKG, s)
        if (eta == null) return
        val now = System.currentTimeMillis()
        lastWazeEta = eta
        lastWazeAt = now
        val a = trackers.values.mapNotNull { it.active }.maxByOrNull { it.t0 } ?: return
        val km = eta.km ?: return
        fun near(target: Double?): Boolean =
            target != null && target > 0.3 && km >= target * 0.7 - 0.5 && km <= target * 1.4 + 0.5
        if (a.tWait == 0L && a.tTrip == 0L && a.wazePick == null && now - a.t0 < 3 * 60_000L && near(a.offer.pickupKm)) {
            a.wazePick = eta.min
        }
        // Маршрут к месту назначения обычно ставят во время ожидания или в первые минуты поездки.
        val tripStage = a.tWait > 0L || a.tTrip > 0L
        val early = a.tTrip == 0L || now - a.tTrip < 3 * 60_000L
        if (tripStage && early && near(a.offer.tripKm)) {
            if (a.tTrip == 0L || a.wazeTrip == null) a.wazeTrip = eta.min
        }
    }

    private val lastEarning = HashMap<Src, Double>()
    private val lastEarningAt = HashMap<Src, Long>()

    /** Записывает заработок за день, только когда число изменилось (или раз в час, чтобы было видно, что смена идёт). */
    private fun noteEarning(src: Src, amount: Double, promo: Int?, now: Long) {
        val prev = lastEarning[src]
        val changed = prev == null || Math.abs(prev - amount) >= 0.01
        val stale = now - (lastEarningAt[src] ?: 0L) > 3600_000L
        if (!changed && !stale) return
        lastEarning[src] = amount
        lastEarningAt[src] = now
        Cfg.shiftStart(this, now)
        val before = Cfg.savedEarning(this, src.name)
        Cfg.saveEarning(this, src.name, amount)
        try { HistoryDb.get(this).insertEarning(now, src.name, amount, promo) } catch (e: Exception) {}
        if (before != null && amount > before) tracker(src).onEarned(amount - before, now)
    }

    // ------------------------------------------------------------------ расчёт

    private fun calibParams(cfg: Config, now: Long): Pair<Double, Double> {
        if (!cfg.autoCalib) return Pair(cfg.manualCalib, cfg.waitMin)
        if (now - calibAt > 60_000L) {
            try {
                // Последние 60 заказов (примерно 1–2 недели работы): если что-то изменится — пассажиры
                // станут быстрее выходить, пробки станут другими — программа подстроится сама.
                val rides = HistoryDb.get(this).recent(60)
                calibCalib = Stats.calibFactor(rides)
                calibWait = Stats.waitMedian(rides) ?: cfg.waitMin
            } catch (e: Exception) {
                calibCalib = 1.0
                calibWait = cfg.waitMin
            }
            calibAt = now
        }
        return Pair(calibCalib, calibWait)
    }

    private fun trafficFactor(ldt: LocalDateTime): Double = traffic.speedAdj() ?: Calc.defaultTraffic(ldt)

    /** Берег по названию сектора назначения Uklon: левобережные слова -> LEFT, иначе RIGHT. Без сектора -> UNKNOWN. */
    private fun districtBank(o: Offer): Bank {
        val d = o.toDistrict
        if (d.isNullOrBlank()) return Bank.UNKNOWN
        return if (Geo.bankByText(d) == Bank.LEFT) Bank.LEFT else Bank.RIGHT
    }

    /** Сектор Uklon надёжнее адреса: если он есть, берег решает только он. */
    private fun textLeft(o: Offer): Boolean =
        if (!o.toDistrict.isNullOrBlank()) Geo.bankByText(o.toDistrict) == Bank.LEFT
        else Geo.bankByText(o.to) == Bank.LEFT

    private fun fallbackLegs(o: Offer): Legs? {
        val tm = o.appTripMin ?: return null
        val pm = o.appPickupMin ?: 4
        return Legs(pm.toDouble(), tm.toDouble(), o.pickupKm ?: 0.0, o.tripKm ?: 0.0, 0.0, false)
    }

    private fun evaluate(cfg: Config, o: Offer, useExact: Boolean): Result? {
        val ldt = LocalDateTime.now()
        val nowMs = System.currentTimeMillis()
        val cp = calibParams(cfg, nowMs)
        val p = Cfg.params(cfg, cp.first, cp.second)
        val cached = if (useExact) (legsCache[o.key] ?: legsAlt[altKey(o)]?.takeIf { it.legs.exact }) else null
        val legs = cached?.legs ?: Calc.quickLegs(o, trafficFactor(ldt)) ?: fallbackLegs(o) ?: return null
        val leftDrop = cached?.leftDrop ?: textLeft(o)
        return Calc.evaluate(o, legs, ldt, leftDrop, Cfg.homeActive(this), p)
    }

    private fun maybeFetchExact(cfg: Config, o: Offer) {
        val key = o.key
        if (legsCache.containsKey(key) || inflight.contains(key)) return
        if (cfg.apiKey.isBlank()) {
            lastError = "нет ключа TomTom: считаю по километрам"
            return
        }
        val failed = failedAt[key]
        if (failed != null && System.currentTimeMillis() - failed < 60_000L) return
        if (!RouteEstimator.quotaOk(this, 4 + o.via.size)) {
            lastError = "лимит запросов TomTom на сегодня исчерпан: считаю по километрам"
            return
        }
        inflight.add(key)
        scope.launch {
            try {
                val loc = Locator.current(this@OrderAccessibilityService)
                val bias = if (loc != null) Coord(loc.latitude, loc.longitude) else null
                val a = RouteEstimator.geocode(this@OrderAccessibilityService, cfg, o.from, bias)
                    ?: throw IllegalStateException("адрес подачи не найден: " + o.from)
                // Название сектора Uklon («Золоті Ворота») помогает TomTom найти правильное место:
                // «ЦУМ» без него может оказаться другим ЦУМом на другом берегу.
                val b = (if (!o.toDistrict.isNullOrBlank())
                    RouteEstimator.geocode(this@OrderAccessibilityService, cfg, o.to + ", " + o.toDistrict, a) else null)
                    ?: RouteEstimator.geocode(this@OrderAccessibilityService, cfg, o.to, bias ?: a)
                    ?: throw IllegalStateException("адрес назначения не найден: " + o.to)
                val viaPts = ArrayList<Coord>()
                for (v in o.via) {
                    val c = RouteEstimator.geocode(this@OrderAccessibilityService, cfg, v, a) ?: break
                    viaPts.add(c)
                }
                // Если хоть одну остановку не нашли, считаем без остановок: проверка по километрам это отсеет.
                val trip = RouteEstimator.route(this@OrderAccessibilityService, cfg, a, b,
                    if (viaPts.size == o.via.size) viaPts else emptyList())
                // Километры, которые написаны в приложениях, точнее наших: берём их за основу.
                // TomTom нужен только для пробок. Если он нашёл не те места (длина маршрута сильно
                // не совпадает с километрами приложения), его время не используем.
                val tomKm = trip.meters / 1000.0
                val appTrip = o.tripKm
                // Берег по сектору Uklon надёжнее координат: если координаты TomTom говорят «левый берег»,
                // а сектор правобережный (или наоборот), TomTom нашёл не то место.
                val textBank = districtBank(o)
                val coordBank = Geo.bank(b.lat, b.lng)
                val bankOk = textBank == Bank.UNKNOWN || coordBank == Bank.UNKNOWN || textBank == coordBank
                val trusted = bankOk && (appTrip == null || (appTrip > 0.2 && tomKm / appTrip >= 0.85 && tomKm / appTrip <= 1.2))
                val tripKm = appTrip ?: tomKm
                val pickKm = o.pickupKm ?: 2.5
                val f = trafficFactor(LocalDateTime.now())
                // Если TomTom нашёл те же места (длина маршрута совпала с километрами приложения), берём его
                // время с пробками: оно считается по живым данным, как в Waze. Иначе считаем по километрам
                // с поправкой, которую мы каждые 10 минут проверяем по реальным маршрутам.
                val legs: Legs
                if (trusted && tomKm > 0.1) {
                    val k = tripKm / tomKm
                    val tripMin = trip.liveSec / 60.0 * k
                    val tripDelay = (trip.liveSec - trip.freeSec) / 60.0 * k
                    val pickMin = Calc.quickMin(pickKm, f)
                    legs = Legs(pickMin, tripMin, pickKm, tripKm, Math.max(0.0, tripDelay), true)
                } else {
                    val tripMin = Calc.quickMin(tripKm, f)
                    val pickMin = Calc.quickMin(pickKm, f)
                    legs = Legs(pickMin, tripMin, pickKm, tripKm, 0.0, false)
                }
                var bank = if (textBank != Bank.UNKNOWN) textBank else if (trusted) coordBank else Bank.UNKNOWN
                if (bank == Bank.UNKNOWN) bank = if (textLeft(o)) Bank.LEFT else Bank.RIGHT
                legsCache[key] = CachedLegs(legs, bank == Bank.LEFT)
                if (legs.exact || legsAlt[altKey(o)]?.legs?.exact != true) legsAlt[altKey(o)] = CachedLegs(legs, bank == Bank.LEFT)
                lastError = ""
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failedAt[key] = System.currentTimeMillis()
                lastError = e.message ?: e.javaClass.simpleName
            } finally {
                inflight.remove(key)
            }
            scheduleScan(0L)
        }
    }

    // ------------------------------------------------------------------ показ

    private fun renderPanel(cfg: Config, src: Src, offer: Offer?, win: IntArray) {
        if (offer == null) {
            shownKeys.remove(src)
            hiddenKeys.remove(src)
            val a = tracker(src).active
            if (a != null) renderRidePanel(cfg, src, a, win) else hud.hidePanel(src)
            return
        }
        val scale = cfg.uiScale.toFloat()
        val r = evaluate(cfg, offer, true)
        shownKeys[src] = offer.key
        if (r == null) {
            if (hiddenKeys[src] != offer.key) {
                hud.showPanel(src, Level.GREY, "нет данных", listOf("Не удалось прочитать км или время заказа"), scale, win)
            }
            return
        }
        if (offer !== testOffer) {
            logOffer(offer, r, false)
            maybeFetchExact(cfg, offer)
            tracker(offer.src).offerSeen(offer, r, System.currentTimeMillis())
        }
        if (hiddenKeys[src] == offer.key) {
            hud.hidePanel(src)
            return
        }
        if (r.level == Level.GREEN && cfg.sound) {
            if (soundedKeys.size > 300) soundedKeys.clear()
            if (soundedKeys.add(offer.key)) beep()
        }
        val head = Format.headline(r) + (if (r.perHour != null) " · " + r.totalMin + " мин" else "")
        val lines = ArrayList(Format.lines(r, offer, traffic.cityIndex(), Cfg.homeActive(this)))
        if (!cfg.details) {
            // Коротко: крупно ₴/час и минуты, под ними только то, что меняет решение.
            val short = ArrayList<String>()
            if (offer.stops > 0) short.add("⚠ " + (offer.stops + 2) + " точки")
            if (r.leftBankWarn) short.add("⚠ левый берег")
            hud.showPanel(src, r.level, head, short, scale, win)
            return
        }
        Hints.needLine(r, offer.price, cfg.greenFrom)?.let { lines.add(it) }
        val ldt = LocalDateTime.now()
        Hints.minutesToRush(ldt)?.let { lines.add("⏰ через " + it + " мин час пик: лучше короткие заказы по правому берегу") }
        val nowMs = System.currentTimeMillis()
        Hints.shiftLine(Cfg.shiftStart(this, nowMs), nowMs, Cfg.earnedToday(this))?.let { lines.add(it) }
        hud.showPanel(src, r.level, head, lines, scale, win)
    }

    /** Записывает каждое увиденное предложение (не чаще раза в 20 минут на одно и то же). */
    private fun logOffer(o: Offer, r: Result, listed: Boolean) {
        val now = System.currentTimeMillis()
        val last = loggedAt[o.key]
        if (last != null && now - last < 20 * 60_000L) return
        if (loggedAt.size > 400) loggedAt.clear()
        loggedAt[o.key] = now
        try {
            HistoryDb.get(this).insertOffer(
                now, o.src.name, o.fromDistrict ?: o.from, o.toDistrict ?: o.to, r.net,
                if (o.priceGross) o.price else null, r.pickupKm, r.tripKm, r.perHour, r.level.name, r.rush,
                traffic.cityIndex(), listed, r.leftDrop
            )
        } catch (e: Exception) {
            lastError = "журнал: " + (e.message ?: "?")
        }
    }

    private fun renderChips(cfg: Config, cards: List<ListCard>, win: IntArray?) {
        if (cards.isEmpty() || win == null) {
            hud.clearChips()
            return
        }
        if (System.currentTimeMillis() - lastScrollAt < 400L) {
            hud.clearChips()
            scheduleScan(450L)
            return
        }
        val scale = cfg.uiScale.toFloat()
        val dens = resources.displayMetrics.density
        val results = ArrayList<Pair<ListCard, Result>>()
        for (c in cards) {
            // Для карточек списка тоже спрашиваем TomTom (результат кэшируется), чтобы метка в списке
            // совпадала с плашкой открытого заказа.
            maybeFetchExact(cfg, c.offer)
            val r = evaluate(cfg, c.offer, true) ?: continue
            results.add(Pair(c, r))
            logOffer(c.offer, r, true)
        }
        var best = -1.0
        for (pr in results) {
            val ph = pr.second.perHour
            if (ph != null && pr.second.level != Level.RED && ph > best) best = ph
        }
        val chips = ArrayList<ChipSpec>()
        for (pr in results) {
            val r = pr.second
            val ph = r.perHour
            val star = if (ph != null && ph == best && results.size > 1) "★ " else ""
            val top = pr.first.rowCy - (14f * scale * dens).toInt()
            val stopMark = if (pr.first.offer.stops > 0) "⚠" + (pr.first.offer.stops + 2) + "т · " else ""
            val leftMark = if (r.leftBankWarn) "ЛБ · " else ""
            chips.add(ChipSpec(star + stopMark + leftMark + Format.chip(r), r.level, pr.first.perKmLeft - (8f * dens).toInt(), top))
        }
        hud.showChips(chips, scale)
    }

    /** 2052.4 -> «2 052» */
    private fun money(v: Double): String = String.format(Locale.US, "%,d", Math.round(v)).replace(',', '\u00A0')

    /** Свёрнута ли плашка идущего заказа (нажатие сворачивает/разворачивает). */
    private val rideCollapsed = HashMap<Src, Boolean>()

    /** Плашка, пока заказ выполняется: прогноз, сколько прошло, Waze и итог смены. */
    private fun renderRidePanel(cfg: Config, src: Src, a: RideTracker.Active, win: IntArray) {
        val r = a.result
        val now = System.currentTimeMillis()
        val min = 60_000.0
        // Пересчёт в реальном времени: прошедшие этапы берём по факту, оставшиеся — по прогнозу или по Waze.
        val we = lastWazeEta
        val wazeLeft = if (we != null && now - lastWazeAt < 90_000L) we.min else null
        val wait = r.waitMin.toDouble()
        val trip = r.tripMin.toDouble()
        val extra = r.overheadMin.toDouble()
        val stage: String
        val live: Double = when {
            a.tTrip > 0L -> {
                stage = "поездка"
                val done = (now - a.t0) / min
                val tripDone = (now - a.tTrip) / min
                val left = wazeLeft ?: Math.max(1.0, trip - tripDone)
                done + left + extra
            }
            a.tWait > 0L -> {
                stage = "ожидание"
                val pick = (a.tWait - a.t0) / min
                val waited = (now - a.tWait) / min
                pick + Math.max(waited, wait) + trip + extra
            }
            else -> {
                stage = "подача"
                val done = (now - a.t0) / min
                val left = wazeLeft ?: Math.max(1.0, r.pickupMin - done)
                done + left + wait + trip + extra
            }
        }
        // Платное ожидание: Uklon поднимает цену заказа прямо на экране (350 -> 358), пересчитываем чистый доход.
        val base = a.offer.price
        val lp = a.livePrice
        val k = if (base != null && base > 0 && lp != null && lp >= base && lp < base * 1.5) lp / base else 1.0
        val net = (r.net ?: 0.0) * k
        val liveTotal = Math.max(1.0, live)
        val livePh = net / liveTotal * 60.0
        val level = when {
            livePh >= cfg.greenFrom -> Level.GREEN
            livePh >= cfg.redBelow -> Level.YELLOW
            Calc.isWeekend(java.time.LocalDateTime.now()) -> Level.GREY
            else -> Level.RED
        }
        val head = "▶ " + money(livePh) + " ₴/час · " + Math.round(liveTotal) + " мин"
        if (rideCollapsed[src] == true) {
            hud.showPanel(src, level, head, emptyList(), cfg.uiScale.toFloat(), win)
            return
        }
        val lines = ArrayList<String>()
        val el = (now - a.t0) / 60000
        lines.add("⏱ Идёт: " + el + " из ~" + Math.round(liveTotal) + " мин · " + stage)
        if (wazeLeft != null) lines.add("🧭 Waze: ещё " + Math.round(wazeLeft) + " мин")
        val diff = Math.round(livePh - (r.perHour ?: livePh))
        val arrow = if (diff > 0) " ↑" else if (diff < 0) " ↓" else ""
        lines.add("📈 При принятии: " + money(r.perHour ?: 0.0) + " ₴/ч · " + r.totalMin + " мин" + arrow)
        if (r.net != null) {
            val plus = net - r.net
            lines.add("💰 Чистыми: ~" + money(net) + " ₴" + (if (plus >= 1.0) " (+" + money(plus) + " ₴ простой)" else ""))
        }
        val start = Cfg.shiftStart(this, now)
        val earned = Cfg.earnedToday(this)
        val sm = (now - start) / 60000.0
        if (sm >= 20 && earned > 0) {
            lines.add("📊 Смена: " + (sm / 60).toInt() + " ч " + (sm % 60).toInt() + " мин · " + money(earned) +
                " ₴ · " + money(earned / (sm / 60.0)) + " ₴/ч")
        }
        val rides = Cfg.shiftRides(this)
        val km = Cfg.shiftKm(this) + (a.offer.pickupKm ?: 0.0) + (a.offer.tripKm ?: 0.0)
        lines.add("🚕 Заказов: " + (rides + 1) + " · ~" + Math.round(km) + " км по заказам")
        hud.showPanel(src, level, head, lines, cfg.uiScale.toFloat(), win)
    }

    private fun onPanelTap(src: Src) {
        if (shownKeys[src] == null && tracker(src).active != null) {
            rideCollapsed[src] = !(rideCollapsed[src] ?: false)
            scheduleScan(0L)
            return
        }
        val k = shownKeys[src]
        if (k != null) hiddenKeys[src] = k
        hud.hidePanel(src)
    }

    private fun onPanelLong() {
        val on = !Cfg.homeActive(this)
        Cfg.setHome(this, on)
        Toast.makeText(
            this,
            if (on) "Режим «еду домой» включён на 3 часа: левый берег не штрафуется" else "Режим «еду домой» выключен",
            Toast.LENGTH_LONG
        ).show()
        scheduleScan(0L)
    }

    /** Проверка расчёта без Bolt/Uklon: показывает плашку на 30 секунд. */
    fun runTest(from: String, to: String, price: Double) {
        testOffer = Offer(Src.BOLT, from, to, price, false, 2.5, null, null, null, null, false)
        testUntil = System.currentTimeMillis() + 30_000L
        hiddenKeys.remove(Src.BOLT)
        // для теста нужен километраж: берём из TomTom, поэтому сразу считаем точно
        val cfg = Cfg.load(this)
        scope.launch {
            try {
                val loc = Locator.current(this@OrderAccessibilityService)
                val bias = if (loc != null) Coord(loc.latitude, loc.longitude) else null
                val a = RouteEstimator.geocode(this@OrderAccessibilityService, cfg, from, bias)
                    ?: throw IllegalStateException("адрес A не найден")
                val b = RouteEstimator.geocode(this@OrderAccessibilityService, cfg, to, bias ?: a)
                    ?: throw IllegalStateException("адрес B не найден")
                val trip = RouteEstimator.route(this@OrderAccessibilityService, cfg, a, b)
                val pk = if (bias != null) RouteEstimator.route(this@OrderAccessibilityService, cfg, bias, a) else null
                val pickMin = if (pk != null) pk.liveSec / 60.0 else Calc.quickMin(2.5, trafficFactor(LocalDateTime.now()))
                var bank = Geo.bank(b.lat, b.lng)
                if (bank == Bank.UNKNOWN) bank = Bank.RIGHT
                val tOffer = Offer(Src.BOLT, from, to, price, false, pk?.let { it.meters / 1000.0 } ?: 2.5, trip.meters / 1000.0, null, null, null, false)
                testOffer = tOffer
                legsCache[tOffer.key] = CachedLegs(
                    Legs(pickMin, trip.liveSec / 60.0, pk?.let { it.meters / 1000.0 } ?: 2.5, trip.meters / 1000.0,
                        Math.max(0.0, (trip.liveSec - trip.freeSec) / 60.0), true),
                    bank == Bank.LEFT
                )
                lastError = ""
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = "тест: " + (e.message ?: e.javaClass.simpleName)
                Toast.makeText(this@OrderAccessibilityService, lastError, Toast.LENGTH_LONG).show()
                testOffer = null
            }
            scheduleScan(0L)
        }
    }

    // ------------------------------------------------------------------ история поездок

    // ------------------------------------------------------------------ отладка

    private fun dump(slot: String, pkg: String, s: Screen) {
        val now = System.currentTimeMillis()
        val sorted = s.nodes.sortedWith(compareBy({ it.t }, { it.l }))
        val body = StringBuilder()
        for (n in sorted) {
            body.append(n.l).append(',').append(n.t).append(',').append(n.r).append(',').append(n.b).append("  ").append(n.text.replace('\n', ' ')).append('\n')
            if (body.length > 7000) break
        }
        val h = body.toString().hashCode()
        if (dumpHash[slot] == h) return
        val last = dumpAt[slot] ?: 0L
        if (now - last < 3000L) return
        dumpHash[slot] = h
        dumpAt[slot] = now
        val head = "пакет " + pkg + ", окно " + s.win.joinToString(",") + ", " +
            String.format(Locale.US, "%tT", java.util.Date(now)) + "\n"
        Cfg.saveDump(this, slot, head + body.toString())
    }

    fun status(): String {
        val sb = StringBuilder()
        val ver = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "?" }
        sb.append("Версия: ").append(ver).append("\n")
        val cp = calibParams(Cfg.load(this), System.currentTimeMillis())
        sb.append("Подстройка по моим заказам: дорога ×").append(String.format(Locale.US, "%.2f", cp.first))
            .append(", ожидание ").append(String.format(Locale.US, "%.1f", cp.second)).append(" мин\n")
        sb.append("Uklon: ").append(if (uklonPkgs.isEmpty()) "не найден (задайте пакет в настройках)" else uklonPkgs.joinToString(", ")).append("\n")
        sb.append("Пробки: ").append(traffic.note).append("\n")
        sb.append("Запросов TomTom сегодня: ").append(Cfg.quotaToday(this)).append(" из ").append(RouteEstimator.DAILY_LIMIT).append("\n")
        val we = lastWazeEta
        sb.append("Waze: ").append(if (we == null) "время пока не прочитано" else
            String.format(Locale.US, "%.0f мин, %s км (%d с назад)", we.min, we.km?.toString() ?: "?", (System.currentTimeMillis() - lastWazeAt) / 1000)).append("\n")
        val nowMs = System.currentTimeMillis()
        sb.append("Смена: ").append(Hints.shiftLine(Cfg.shiftStart(this, nowMs), nowMs, Cfg.earnedToday(this)) ?: "заработок ещё не прочитан").append("\n")
        sb.append("Режим «домой»: ").append(if (Cfg.homeActive(this)) "включён" else "выключен").append("\n")
        sb.append("Последний скан: ").append(lastScan.replace("\n", "; ")).append("\n")
        if (lastError.isNotBlank()) sb.append("Ошибка: ").append(lastError).append("\n")
        return sb.toString()
    }
}
