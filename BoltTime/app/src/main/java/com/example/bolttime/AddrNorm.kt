package com.example.bolttime

/** Приводит адреса из Bolt и Uklon к виду, который понимает поиск адресов. */
object AddrNorm {
    private val entrance = Regex("""[,\s]*(?:під['’ʼ`]?їзд|подъезд|під\.|под\.)\s*\d+[а-яa-z]?""", RegexOption.IGNORE_CASE)
    private val cityParen = Regex("""\s*\(\s*(?:київ|киев|kyiv|kiev)[^)]*\)?""", RegexOption.IGNORE_CASE)
    private val entranceParen = Regex("""\s*\(\s*(?:вхід|вход)[^)]*\)?""", RegexOption.IGNORE_CASE)
    private val typeWord = Regex(
        """^(.*?)\s+(вулиця|улица|проспект|просп\.|бульвар|провулок|переулок|площа|площадь|шосе|алея|набережна|узвіз|проїзд|тупик|дорога)(?![\p{L}])[,]?\s*(.*)$""",
        RegexOption.IGNORE_CASE
    )
    private val streetPart = Regex(
        """(вул|ул\.|улиц|просп|бульв|пров|площ|пл\.|шосе|набереж|узвіз|алея|street|\bst\b|avenue|\bave\b|road|\brd\b)""",
        RegexOption.IGNORE_CASE
    )

    private val parenAny = Regex("""\s*\([^)]*\)?""")
    private val houseTail = Regex("""[,\s]+\d[\p{L}\d/\-]*.*$""")
    private val houseHead = Regex("""^\d[\p{L}\d/\-]*,?\s*""")

    /** Для статистики: адрес без номера дома и подъезда (остаётся только улица или название места). */
    fun coarse(raw: String): String {
        var s = raw.replace('\n', ' ').trim()
        s = parenAny.replace(s, "")
        s = entrance.replace(s, "")
        s = houseHead.replace(s, "")
        s = houseTail.replace(s, "")
        return s.trim().trim(',').trim()
    }

    fun clean(raw: String): String {
        var s = raw.replace('\n', ' ').trim()
        s = entrance.replace(s, "")
        s = cityParen.replace(s, "")
        s = entranceParen.replace(s, "")
        s = s.replace(Regex("""\s+,"""), ",").replace(Regex("""\s{2,}"""), " ").trim().trim(',').trim()
        val m = typeWord.matchEntire(s)
        if (m != null && m.groupValues[1].isNotBlank()) {
            val name = m.groupValues[1].trim().trim(',')
            val type = m.groupValues[2].lowercase()
            val rest = m.groupValues[3].trim()
            s = if (rest.isEmpty()) "$type $name" else "$type $name, $rest"
        }
        return s
    }

    /** Варианты запроса: сначала самый точный, потом запасной. */
    fun candidates(raw: String, city: String): List<String> {
        val out = ArrayList<String>()
        val parts = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        var street: String? = null
        for (p in parts) {
            if (p.any { it.isDigit() } && streetPart.containsMatchIn(p)) {
                street = p
                break
            }
        }
        val full = clean(raw)
        if (street != null) {
            out.add(withCity(clean(street), city))
            out.add(withCity(full, city))
        } else {
            out.add(withCity(full, city))
        }
        return out.distinct()
    }

    private fun withCity(s: String, city: String): String {
        if (city.isBlank()) return s
        val c = city.trim()
        return if (s.contains(c, ignoreCase = true)) s else "$s, $c"
    }
}
