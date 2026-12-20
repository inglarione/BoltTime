package com.example.bolttime

/** Левый и правый берег Днепра в Киеве. Линия реки приблизительная (до ~1 км у самой воды). */
object Geo {
    // {широта, долгота оси реки}, по широте с юга на север
    private val knots: Array<DoubleArray> = arrayOf(
        doubleArrayOf(50.28, 30.600),
        doubleArrayOf(50.33, 30.595),
        doubleArrayOf(50.37, 30.590),
        doubleArrayOf(50.40, 30.585),
        doubleArrayOf(50.42, 30.573),
        doubleArrayOf(50.44, 30.569),
        doubleArrayOf(50.47, 30.545),
        doubleArrayOf(50.51, 30.553),
        doubleArrayOf(50.55, 30.545),
        doubleArrayOf(50.60, 30.530),
    )

    fun riverLon(lat: Double): Double {
        if (lat <= knots[0][0]) return knots[0][1]
        if (lat >= knots[knots.size - 1][0]) return knots[knots.size - 1][1]
        for (i in 0 until knots.size - 1) {
            val a = knots[i]
            val b = knots[i + 1]
            if (lat >= a[0] && lat <= b[0]) {
                val f = (lat - a[0]) / (b[0] - a[0])
                return a[1] + f * (b[1] - a[1])
            }
        }
        return knots[0][1]
    }

    fun bank(lat: Double, lon: Double): Bank {
        val d = lon - riverLon(lat)
        return if (d > 0.006) Bank.LEFT else if (d < -0.006) Bank.RIGHT else Bank.UNKNOWN
    }

    private val leftWords: List<String> = listOf(
        "осокорк", "позняк", "харківськ", "харьковск", "дарниц", "бортнич", "троєщин", "троещин",
        "русанівк", "русановк", "березняк", "воскресенк", "соцміст", "райдужн", "радужн",
        "вигурівщин", "выгуровщин", "деснянськ", "деснянск", "лівобереж", "левобереж", "рембаза",
        "червоний хутір", "красный хутор", "гідропарк", "гидропарк", "микільська слоб", "микольська слоб",
        "вишеньки", "нижні сади", "лісовий масив", "лесной масив", "славутич", "бажана", "бориспільськ",
        "бориспольск", "ревуцького", "ревуцкого", "ватутіна", "ватутина", "дніпровська наб",
        "днепровская наб",
    )

    /** Район из подписи в Uklon ("Осокорки Чавдар", "Позняки") или адрес. UNKNOWN, если не распознали. */
    fun bankByText(s: String?): Bank {
        if (s == null) return Bank.UNKNOWN
        val t = s.lowercase()
        for (w in leftWords) if (t.contains(w)) return Bank.LEFT
        return Bank.UNKNOWN
    }
}
