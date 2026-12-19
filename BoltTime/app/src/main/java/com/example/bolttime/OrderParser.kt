package com.example.bolttime

object OrderParser {
    data class Order(val from: String, val to: String, val price: Double?, val currency: String?)

    private val money = Regex(
        """(\d+(?:[.,]\d{1,2})?)\s*(₴|грн|UAH|zł|PLN|€|EUR|\$|USD|lei|RON)""",
        RegexOption.IGNORE_CASE
    )
    // число + единица измерения: "2.5 км", "3 хв", "5 min"
    private val unit = Regex("""\d\s*(км|km|хв|мин|min)(?![\p{L}])""", RegexOption.IGNORE_CASE)
    private val street = Regex(
        """(вул|ул\.|улиц|просп|бульв|пров|площ|пл\.|шосе|набереж|street|\bst\b|avenue|\bave\b|road|\brd\b)""",
        RegexOption.IGNORE_CASE
    )

    private fun isAddress(s: String): Boolean {
        if (s.length !in 6..120) return false
        if (money.containsMatchIn(s) || unit.containsMatchIn(s) || s.contains('★') || s.contains('%')) return false
        if (!s.any { it.isLetter() }) return false
        return s.any { it.isDigit() } || street.containsMatchIn(s)
    }

    /** texts — все строки с экрана сверху вниз. Первый адрес = точка A, второй = точка B. */
    fun parse(texts: List<String>): Order? {
        val addrs = ArrayList<String>()
        for (t in texts) {
            if (isAddress(t) && t != addrs.lastOrNull() && t !in addrs) addrs.add(t)
            if (addrs.size == 2) break
        }
        if (addrs.size < 2) return null

        var price: Double? = null
        var cur: String? = null
        for (t in texts) {
            val m = money.find(t) ?: continue
            price = m.groupValues[1].replace(',', '.').toDoubleOrNull()
            cur = m.groupValues[2]
            break
        }
        return Order(addrs[0], addrs[1], price, cur)
    }
}
