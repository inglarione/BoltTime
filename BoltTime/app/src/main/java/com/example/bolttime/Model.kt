package com.example.bolttime

enum class Src { BOLT, UKLON }
enum class Bank { LEFT, RIGHT, UNKNOWN }
enum class Phase { NONE, TO_PICKUP, WAIT, TRIP }
enum class Level { GREEN, YELLOW, RED, GREY }

/** Один видимый на экране текст с его рамкой в экранных пикселях. */
data class Node(val text: String, val l: Int, val t: Int, val r: Int, val b: Int) {
    val cx: Int get() = (l + r) / 2
    val cy: Int get() = (t + b) / 2
    val h: Int get() = b - t
    val w: Int get() = r - l
}

/** Заказ, прочитанный с экрана. price у Bolt уже после комиссии, у Uklon — до комиссии (gross). */
data class Offer(
    val src: Src,
    val from: String,
    val to: String,
    val price: Double?,
    val priceGross: Boolean,
    val pickupKm: Double?,
    val tripKm: Double?,
    val appPickupMin: Int?,
    val appTripMin: Int?,
    val perKm: Double?,
    val cash: Boolean?,
    val fromDistrict: String? = null,
    val toDistrict: String? = null,
    /** Промежуточных остановок (0 — обычный заказ A → B). */
    val stops: Int = 0,
    /** Адреса промежуточных остановок по порядку (A → via… → B). */
    val via: List<String> = emptyList(),
) {
    val key: String get() = src.name + "|" + from + "|" + to + "|" + (price ?: 0.0)
}

/** Настройки расчёта. */
data class Params(
    val waitMin: Double,
    val overheadMin: Double,
    val calib: Double,
    val redBelow: Double,
    val greenFrom: Double,
    val commCash: Double,
    val commCard: Double,
    val commExtra: Double,
    val weekendNoRed: Boolean,
    val leftBankWarn: Boolean,
)

/** Время в пути по двум отрезкам (минуты, без калибровки). */
data class Legs(
    val pickupMin: Double,
    val tripMin: Double,
    val pickupKm: Double,
    val tripKm: Double,
    val delayMin: Double,
    val exact: Boolean,
)

data class Result(
    val totalMin: Int,
    val pickupMin: Int,
    val waitMin: Int,
    val tripMin: Int,
    val overheadMin: Int,
    val net: Double?,
    val perHour: Double?,
    val level: Level,
    val pickupKm: Double,
    val tripKm: Double,
    val delayMin: Int,
    val exact: Boolean,
    val rush: Boolean,
    val weekend: Boolean,
    val leftBankWarn: Boolean,
    val leftDrop: Boolean,
    val rawMoveMin: Double,
    val totalExact: Double,
    val commissionPct: Double,
)

/** Запись истории: прогноз и факт. */
data class Ride(
    val id: Long,
    val ts: Long,
    val src: String,
    val from: String,
    val to: String,
    val net: Double?,
    val predTotal: Double,
    val predMoveRaw: Double,
    val predWait: Double,
    val predPerHour: Double?,
    val actMove: Double?,
    val actWait: Double?,
    val actTotal: Double?,
    val actPerHour: Double?,
    val rush: Boolean,
    val leftWarn: Boolean,
    val wazePick: Double? = null,
    val wazeTrip: Double? = null,
    val paid: Double? = null,
    val fromD: String? = null,
    val toD: String? = null,
    val predPick: Double? = null,
    val predTrip: Double? = null,
    val actPick: Double? = null,
    val actTrip: Double? = null,
    val stops: Int = 0,
    /** На сколько вырос баланс приложения за эту поездку. */
    val earned: Double? = null,
    /** ok, cancel (отменён), restored (восстановлен по балансу), merged (старая склейка). null = старая запись. */
    val status: String? = null,
    /** Км заказа (подача + поездка), только для счётчика смены, в базу не пишется. */
    val km: Double? = null,
) {
    val counted: Boolean get() = status == null || status == RideTracker.OK
}
