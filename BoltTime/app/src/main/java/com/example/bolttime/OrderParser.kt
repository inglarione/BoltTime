package com.example.bolttime

/** Общие приёмы разбора текста с экрана. Без Android. */
object Parse {
    val moneyRe = Regex("""(\d+(?:[.,]\d{1,2})?)\s*(?:₴|грн|UAH)""", RegexOption.IGNORE_CASE)
    val perKmRe = Regex("""(\d+(?:[.,]\d+)?)\s*(?:₴|грн)\s*/\s*(?:km|км)""", RegexOption.IGNORE_CASE)
    val kmLineRe = Regex("""^\s*(\d+(?:[.,]\d+)?)\s*(?:км|km)\s*$""", RegexOption.IGNORE_CASE)
    val minKmLineRe = Regex("""(\d+)\s*(?:мин|хв|min)\.?\s*[•·|,\-]*\s*(\d+(?:[.,]\d+)?)\s*(?:km|км)""", RegexOption.IGNORE_CASE)
    val minOnlyRe = Regex("""^\s*(\d+)\s*(?:мин|хв|min)\.?\s*$""", RegexOption.IGNORE_CASE)
    val kmBulletRe = Regex("""^\s*[•·|]?\s*(\d+(?:[.,]\d+)?)\s*(?:km|км)\s*$""", RegexOption.IGNORE_CASE)
    val numRe = Regex("""^\d+(?:[.,]\d+)?$""")
    val priceOnlyRe = Regex("""^\s*\d+(?:[.,]\d{1,2})?\s*(?:₴|грн)\s*$""", RegexOption.IGNORE_CASE)

    private val kmAny = Regex("""\d\s*(?:km|км)(?![\p{L}])""", RegexOption.IGNORE_CASE)
    private val minAny = Regex("""\d\s*(?:мин|хв|min)(?![\p{L}])""", RegexOption.IGNORE_CASE)
    private val bonusRe = Regex("""(включ|бонус|bonus|чаев|чайов|надбав)""", RegexOption.IGNORE_CASE)
    private val streetRe = Regex(
        """(вул|ул\.|улиц|просп|бульв|пров|площ|пл\.|шосе|набереж|узвіз|алея|street|\bst\b|avenue|\bave\b|road|\brd\b|metro|метро)""",
        RegexOption.IGNORE_CASE
    )
    private val junkRe = Regex(
        """(отказ|відмов|комисс|комісі|оплата|по карте|вне радиуса|поза радіус|приоритет|пріоритет|принять|прийняти|проведіть|проведите|поїздок|подачу|зв.язатися|райдер|стандарт|комфорт|эконом|економ|бізнес|бизнес|увімкнути|ланцюг)""",
        RegexOption.IGNORE_CASE
    )
    private val units: Set<String> = setOf("₴", "грн", "км", "km")

    fun sorted(nodes: List<Node>): List<Node> = nodes.sortedWith(compareBy({ it.t }, { it.l }))

    /** Склеивает «число» и стоящую рядом единицу («₴», «км») в один узел. */
    fun mergeUnits(src: List<Node>): List<Node> {
        val nodes = sorted(src)
        val used = BooleanArray(nodes.size)
        val out = ArrayList<Node>()
        for (i in nodes.indices) {
            if (used[i]) continue
            val a = nodes[i]
            used[i] = true
            var merged: Node? = null
            if (numRe.matches(a.text.trim())) {
                for (k in nodes.indices) {
                    if (k == i || used[k]) continue
                    val c = nodes[k]
                    if (c.text.trim().lowercase() !in units) continue
                    val rowOk = Math.abs(c.cy - a.cy) <= maxOf(a.h, c.h) * 0.6
                    val gapOk = c.l >= a.r - 6 && c.l - a.r <= maxOf(a.h, 16) * 2
                    if (rowOk && gapOk) {
                        used[k] = true
                        merged = Node(a.text.trim() + " " + c.text.trim(), a.l, minOf(a.t, c.t), c.r, maxOf(a.b, c.b))
                        break
                    }
                }
            }
            out.add(merged ?: a)
        }
        return sorted(out)
    }

    class PriceHit(val node: Node, val value: Double)

    /** Основная цена заказа: пропускает «+13,60 ₴ включено» и «22,16 ₴/km». */
    fun findPrice(nodes: List<Node>): PriceHit? {
        for (n in nodes) {
            val t = n.text
            if (bonusRe.containsMatchIn(t)) continue
            for (m in moneyRe.findAll(t)) {
                val before = t.substring(0, m.range.first).trimEnd()
                val after = t.substring(m.range.last + 1).trimStart()
                if (before.endsWith("+") || after.startsWith("/")) continue
                val v = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: continue
                return PriceHit(n, v)
            }
        }
        return null
    }

    fun findPerKm(nodes: List<Node>): Double? {
        for (n in nodes) {
            val m = perKmRe.find(n.text) ?: continue
            return m.groupValues[1].replace(',', '.').toDoubleOrNull()
        }
        return null
    }

    fun isAddressLike(raw: String): Boolean {
        val s = raw.trim()
        if (s.length < 6 || s.length > 140) return false
        if (moneyRe.containsMatchIn(s) || s.contains('★') || s.contains('%') || s.contains('→')) return false
        if (kmAny.containsMatchIn(s) || minAny.containsMatchIn(s)) return false
        if (junkRe.containsMatchIn(s)) return false
        if (!s.any { it.isLetter() }) return false
        return s.any { it.isDigit() } || streetRe.containsMatchIn(s) || s.contains(',')
    }

    /** Мягкая проверка для строки рядом с километрами в списке Uklon. */
    fun isAddressLoose(raw: String): Boolean {
        val s = raw.trim()
        if (s.length < 4) return false
        if (moneyRe.containsMatchIn(s) || kmAny.containsMatchIn(s) || minAny.containsMatchIn(s)) return false
        if (junkRe.containsMatchIn(s)) return false
        if (numRe.matches(s)) return false
        return s.any { it.isLetter() }
    }

    fun cashFlag(nodes: List<Node>): Boolean? {
        for (n in nodes) {
            val t = n.text.lowercase()
            if (t.contains("налич") || t.contains("готівк")) return true
        }
        for (n in nodes) {
            val t = n.text.lowercase()
            if (t.contains("по карте") || t.contains("карткою") || t.contains("картка")) return false
        }
        return null
    }
}

/** Всплывающий заказ в Bolt Driver. */
object BoltParser {
    private val acceptRe = Regex("""^\s*(принять|прийняти|accept)""", RegexOption.IGNORE_CASE)

    fun parse(src: List<Node>): Offer? {
        val nodes = Parse.mergeUnits(src)
        if (nodes.none { acceptRe.containsMatchIn(it.text) }) return null
        val ph = Parse.findPrice(nodes) ?: return null
        val below = nodes.filter { it !== ph.node && it.t >= ph.node.t - 2 }

        // строки «5 мин • 2.6 km»: первая — подача, вторая — поездка
        val rows = ArrayList<Triple<Int, Int, Double>>() // top, minutes, km
        for (n in below) {
            val m = Parse.minKmLineRe.find(n.text) ?: continue
            val km = m.groupValues[2].replace(',', '.').toDoubleOrNull() ?: continue
            rows.add(Triple(n.t, m.groupValues[1].toInt(), km))
        }
        if (rows.size < 2) {
            // запасной вариант: минуты и километры в разных узлах на одной строке
            val mins = below.filter { Parse.minOnlyRe.matches(it.text) }
            val kms = below.filter { Parse.kmBulletRe.matches(it.text) }
            rows.clear()
            for (mn in mins) {
                val km = kms.firstOrNull { Math.abs(it.cy - mn.cy) <= maxOf(it.h, mn.h) && it.l >= mn.l } ?: continue
                val mv = Parse.minOnlyRe.find(mn.text)!!.groupValues[1].toInt()
                val kv = Parse.kmBulletRe.find(km.text)!!.groupValues[1].replace(',', '.').toDoubleOrNull() ?: continue
                rows.add(Triple(mn.t, mv, kv))
            }
        }
        rows.sortBy { it.first }

        val addrs = ArrayList<String>()
        for (n in below) {
            val t = n.text.trim()
            if (Parse.isAddressLike(t) && t !in addrs) addrs.add(t)
            if (addrs.size == 2) break
        }
        if (addrs.size < 2) return null

        return Offer(
            src = Src.BOLT,
            from = addrs[0],
            to = addrs[1],
            price = ph.value,
            priceGross = false,
            pickupKm = if (rows.size >= 1) rows[0].third else null,
            tripKm = if (rows.size >= 2) rows[1].third else null,
            appPickupMin = if (rows.size >= 1) rows[0].second else null,
            appTripMin = if (rows.size >= 2) rows[1].second else null,
            perKm = Parse.findPerKm(nodes),
            cash = Parse.cashFlag(nodes),
        )
    }
}

/** rowCy — середина строки с ценой, perKmLeft — левый край надписи «₴/км» (метка рисуется слева от неё). */
class ListCard(val offer: Offer, val top: Int, val bottom: Int, val rowCy: Int, val perKmLeft: Int)

/** Uklon Driver: подробности одного заказа и список «Ефір». */
object UklonParser {
    private val acceptRe = Regex("""^\s*(прийняти|принять)""", RegexOption.IGNORE_CASE)
    private val listMarkRe = Regex("""^\s*(на зараз|на час|ефір)""", RegexOption.IGNORE_CASE)
    private val districtRe = Regex("""^\s*(.+?)\s*→\s*(.+?)\s*$""")
    private val appMinRe = Regex("""(\d+)\s*хв\s+на\s+подачу""", RegexOption.IGNORE_CASE)

    fun isDetail(nodes: List<Node>): Boolean = nodes.any { acceptRe.containsMatchIn(it.text) }

    fun parseDetail(src: List<Node>): Offer? {
        val nodes = Parse.mergeUnits(src)
        if (!isDetail(nodes)) return null
        val ph = Parse.findPrice(nodes) ?: return null

        val kmNodes = nodes.filter { Parse.kmLineRe.matches(it.text.trim()) }.sortedWith(compareBy({ it.t }, { it.l }))
        if (kmNodes.isEmpty()) return null
        fun kmVal(n: Node): Double =
            Parse.kmLineRe.find(n.text.trim())!!.groupValues[1].replace(',', '.').toDouble()
        val tripNode: Node = kmNodes.firstOrNull { Math.abs(it.cy - ph.node.cy) <= maxOf(it.h, ph.node.h) * 0.7 } ?: kmNodes[0]
        val pickNode: Node? = kmNodes.firstOrNull { it !== tripNode }
        val lastKmBottom = kmNodes.maxOf { it.b }

        val addrs = ArrayList<String>()
        for (n in nodes) {
            if (n.t < lastKmBottom - 2) continue
            val t = n.text.trim()
            if (Parse.isAddressLike(t) && t !in addrs) addrs.add(t)
            if (addrs.size == 2) break
        }
        if (addrs.size < 2) return null

        var d1: String? = null
        var d2: String? = null
        for (n in nodes) {
            val m = districtRe.find(n.text) ?: continue
            if (n.text.length < 70) {
                d1 = m.groupValues[1]
                d2 = m.groupValues[2]
                break
            }
        }
        var appMin: Int? = null
        for (n in nodes) {
            val m = appMinRe.find(n.text) ?: continue
            appMin = m.groupValues[1].toInt()
            break
        }
        return Offer(
            src = Src.UKLON,
            from = addrs[0],
            to = addrs[1],
            price = ph.value,
            priceGross = true,
            pickupKm = if (pickNode != null) kmVal(pickNode) else null,
            tripKm = kmVal(tripNode),
            appPickupMin = appMin,
            appTripMin = null,
            perKm = Parse.findPerKm(nodes),
            cash = Parse.cashFlag(nodes),
            fromDistrict = d1,
            toDistrict = d2,
        )
    }

    /** Карточки списка «Ефір»: у каждой цена, километры, адреса. win = [l, t, r, b] окна Uklon. */
    fun parseList(src: List<Node>, win: IntArray): List<ListCard> {
        val nodes = Parse.mergeUnits(src)
        if (isDetail(nodes)) return emptyList()
        if (nodes.none { listMarkRe.containsMatchIn(it.text) }) return emptyList()
        val prices = nodes.filter { Parse.priceOnlyRe.matches(it.text) }.sortedBy { it.t }
        val out = ArrayList<ListCard>()
        val leftLimit = win[0] + ((win[2] - win[0]) * 0.28).toInt()
        for (i in prices.indices) {
            val p = prices[i]
            val top = p.t - p.h / 2
            val bottom = if (i + 1 < prices.size) prices[i + 1].t - prices[i + 1].h / 2 else win[3]
            val inCard = nodes.filter { it !== p && it.t >= top && it.t < bottom }

            val units = inCard.filter { val u = it.text.trim().lowercase(); u == "км" || u == "km" }
            val kms = ArrayList<Pair<Node, Double>>()
            for (n in inCard) {
                if (n.l > leftLimit) continue
                val t = n.text.trim()
                val m = Parse.kmLineRe.find(t)
                if (m != null) {
                    val v = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: continue
                    kms.add(Pair(n, v))
                } else if (Parse.numRe.matches(t)) {
                    val hasUnit = units.any {
                        it.t >= n.b - n.h / 2 && it.t - n.b <= n.h * 1.6 && Math.abs(it.cx - n.cx) <= maxOf(n.w, it.w)
                    }
                    if (hasUnit) {
                        val v = t.replace(',', '.').toDoubleOrNull() ?: continue
                        kms.add(Pair(n, v))
                    }
                }
            }
            kms.sortBy { it.first.t }
            if (kms.size < 2) continue

            fun rowAddr(km: Node): Node? {
                var best: Node? = null
                for (n in inCard) {
                    if (n.l < km.r - 2) continue
                    if (Math.abs(n.t - km.t) > km.h * 1.2 + 6) continue
                    if (!Parse.isAddressLoose(n.text)) continue
                    if (best == null || n.text.length > best.text.length) best = n
                }
                return best
            }
            fun district(a: Node?): String? {
                if (a == null) return null
                for (n in inCard) {
                    if (n === a) continue
                    if (Math.abs(n.l - a.l) > 14) continue
                    if (n.t < a.b - 4 || n.t - a.b > a.h * 1.3) continue
                    val t = n.text.trim()
                    if (t.any { it.isDigit() } || !t.any { it.isLetter() }) continue
                    return t
                }
                return null
            }
            val a1 = rowAddr(kms[0].first)
            val a2 = rowAddr(kms[1].first)
            val offer = Offer(
                src = Src.UKLON,
                from = a1?.text?.trim() ?: "?",
                to = a2?.text?.trim() ?: "?",
                price = p.text.let { t -> Parse.moneyRe.find(t)?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull() },
                priceGross = true,
                pickupKm = kms[0].second,
                tripKm = kms[1].second,
                appPickupMin = null,
                appTripMin = null,
                perKm = Parse.findPerKm(inCard),
                cash = null,
                fromDistrict = district(a1),
                toDistrict = district(a2),
            )
            if (offer.price == null) continue
            val pk = inCard.firstOrNull { Parse.perKmRe.containsMatchIn(it.text) }
            out.add(ListCard(offer, top, bottom, p.cy, pk?.l ?: (win[2] - (win[2] - win[0]) / 3)))
        }
        return out
    }
}

/** Этап активного заказа по тексту экрана. Тексты Bolt в активной фазе — предположение, уточняется по дампам. */
object PhaseDetector {
    private val timerRe = Regex("""^\s*(\d{1,2}):(\d{2})\s*$""")

    fun uklon(nodes: List<Node>): Phase {
        val all = nodes.joinToString("\n") { it.text }.lowercase()
        if (all.contains("прийняти")) return Phase.NONE
        if (all.contains("завершити") || all.contains("закінчити поїздку")) return Phase.TRIP
        if (all.contains("почати поїздку")) return Phase.WAIT
        if (all.contains("на місці") && (all.contains("зв'язатися") || all.contains("зв’язатися") || all.contains("дії"))) return Phase.TO_PICKUP
        if (all.contains("зв'язатися") || all.contains("зв’язатися")) return Phase.TO_PICKUP
        return Phase.NONE
    }

    fun bolt(nodes: List<Node>): Phase {
        val all = nodes.joinToString("\n") { it.text }.lowercase()
        if (all.contains("принять") || all.contains("прийняти")) return Phase.NONE
        if (all.contains("завершить поездку") || all.contains("завершити поїздку") || all.contains("завершить")) return Phase.TRIP
        if (all.contains("начать поездку") || all.contains("почати поїздку")) return Phase.WAIT
        if (all.contains("я на месте") || all.contains("прибыл") || all.contains("на месте")) return Phase.TO_PICKUP
        return Phase.NONE
    }

    /** Таймер ожидания «02:06», если он на экране. */
    fun waitTimerSec(nodes: List<Node>): Int? {
        for (n in nodes) {
            val m = timerRe.find(n.text) ?: continue
            return m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt()
        }
        return null
    }
}
