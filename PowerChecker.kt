package com.example.dtek.model

import com.example.dtek.internet.DetekClient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.util.Calendar
import java.util.TimeZone

// isOn: true = світло є, false = немає, null = невідомо
data class PowerStatus(val isOn: Boolean?, val note: String = "")

// slots: 48 значень по 30 хв: 0 = світло є, 1 = немає, 2 = можливе відключення
data class QueueDay(val queue: String, val slots: IntArray, val text: String)
data class DayInfo(val title: String, val isToday: Boolean, val queues: List<QueueDay>)
data class Schedule(
    val queues: List<String>,
    val emergency: String?,
    val days: List<DayInfo>,
    val nowSlot: Int
)
data class ScheduleResult(val schedule: Schedule? = null, val error: String? = null)

object PowerChecker {
    private val KYIV = TimeZone.getTimeZone("Europe/Kiev")
    private val DAY_NAMES = arrayOf("Нд", "Пн", "Вт", "Ср", "Чт", "Пт", "Сб")

    // ---------- Поточний стан світла ----------

    // Блокуюча функція: викликати з фонового потоку
    fun check(addresses: List<Address>): Map<Address, PowerStatus> {
        val targets = addresses.filter { it.num.isNotEmpty() }
        if (targets.isEmpty()) return emptyMap()

        var html = try {
            DetekClient.getPage()
        } catch (e: Exception) {
            return targets.associateWith { PowerStatus(null, "Немає зв'язку з сайтом") }
        }
        var csrf = DetekClient.parseCsrf(html)
        var days = parseFact(html)
        val client = DetekClient()
        val cache = HashMap<String, JsonObject?>()
        var refreshed = false
        val result = LinkedHashMap<Address, PowerStatus>()

        for (a in targets) {
            val key = a.city + "|" + a.street
            if (!cache.containsKey(key)) {
                val street = Address(city = a.city, street = a.street)
                var resp = client.request(csrf, street)
                if (resp.isEmpty() && !refreshed) {
                    // можливо, сесія застаріла: один раз оновлюємо сторінку
                    refreshed = true
                    try {
                        html = DetekClient.getPage(true)
                        csrf = DetekClient.parseCsrf(html)
                        days = parseFact(html)
                        resp = client.request(csrf, street)
                    } catch (e: Exception) {
                        // лишаємо порожню відповідь
                    }
                }
                cache[key] = try {
                    Json.parseToJsonElement(resp).jsonObject["data"] as? JsonObject
                } catch (e: Exception) {
                    null
                }
            }
            val streetData = cache[key]
            result[a] = if (streetData == null) {
                PowerStatus(null, "Немає даних від сайту")
            } else {
                evaluate(streetData[a.num] as? JsonObject, days)
            }
        }
        return result
    }

    // ---------- Графік для вікна адреси ----------

    // Блокуюча функція: викликати з фонового потоку
    fun loadSchedule(address: Address): ScheduleResult {
        if (address.num.isEmpty()) {
            return ScheduleResult(error = "Для цієї адреси не вибрано будинок.")
        }
        var html = try {
            DetekClient.getPage()
        } catch (e: Exception) {
            return ScheduleResult(error = "Не вдалося завантажити сторінку: ${e.message}")
        }
        var csrf = DetekClient.parseCsrf(html)
        val client = DetekClient()
        val street = Address(city = address.city, street = address.street)
        var resp = client.request(csrf, street)
        if (resp.isEmpty()) {
            try {
                html = DetekClient.getPage(true)
                csrf = DetekClient.parseCsrf(html)
                resp = client.request(csrf, street)
            } catch (e: Exception) {
                // лишаємо порожню відповідь
            }
        }
        if (resp.isEmpty()) {
            return ScheduleResult(error = "Сайт не повернув дані по вулиці.\n${client.lastResponse}")
        }

        val house = try {
            (Json.parseToJsonElement(resp).jsonObject["data"] as? JsonObject)
                ?.get(address.num) as? JsonObject
        } catch (e: Exception) {
            null
        } ?: return ScheduleResult(error = "Будинок ${address.num} не знайдено у відповіді сайту.")

        val queues = (house["sub_type_reason"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()

        val start = house.str("start_date")
        val emergency = if (start.isNotEmpty()) {
            val end = house.str("end_date")
            val kind = listOf(house.str("type"), house.str("sub_type"))
                .filter { it.isNotEmpty() }.joinToString(", ")
            "Аварійне відключення: $start" +
                (if (end.isNotEmpty()) " — $end" else "") +
                (if (kind.isNotEmpty()) " ($kind)" else "")
        } else null

        val facts = parseFact(html)
            ?: return ScheduleResult(error = "Графік на сторінці не знайдено.")

        val keys = facts.keys.mapNotNull { it.toLongOrNull() }.sorted()
        val now = Calendar.getInstance(KYIV)
        val todayIdx = keys.indexOfFirst { sameDay(it, now) }
        val shown = if (todayIdx >= 0) keys.drop(todayIdx) else keys.takeLast(2)

        val days = shown.mapIndexed { i, ts ->
            val cal = Calendar.getInstance(KYIV)
            cal.timeInMillis = ts * 1000
            val date = "${DAY_NAMES[cal.get(Calendar.DAY_OF_WEEK) - 1]} " +
                "%02d.%02d".format(cal.get(Calendar.DAY_OF_MONTH), cal.get(Calendar.MONTH) + 1)
            val isToday = todayIdx >= 0 && i == 0
            val label = when {
                isToday -> "Сьогодні, $date"
                todayIdx >= 0 && i == 1 -> "Завтра, $date"
                else -> date
            }
            val dayObj = facts[ts.toString()] as? JsonObject
            val perQueue = queues.mapNotNull { q ->
                (dayObj?.get(q) as? JsonObject)?.let {
                    val slots = toSlots(it)
                    QueueDay(q.removePrefix("GPV"), slots, slotsToText(slots))
                }
            }
            DayInfo(label, isToday, perQueue)
        }

        val nowSlot = now.get(Calendar.HOUR_OF_DAY) * 2 + if (now.get(Calendar.MINUTE) >= 30) 1 else 0
        return ScheduleResult(schedule = Schedule(queues.map { it.removePrefix("GPV") }, emergency, days, nowSlot))
    }

    // ---------- Спільні функції ----------

    private fun parseFact(html: String): JsonObject? = try {
        Json.parseToJsonElement(DetekClient.parseVar(html, "fact")).jsonObject["data"] as? JsonObject
    } catch (e: Exception) {
        null
    }

    private fun JsonObject.str(key: String): String =
        (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun fmt(minutes: Int) = "%02d:%02d".format(minutes / 60, minutes % 60)

    // 0 = світло є, 1 = немає, 2 = можливе відключення. 48 слотів по 30 хв.
    private fun toSlots(hours: JsonObject): IntArray {
        val slots = IntArray(48)
        for (h in 1..24) {
            val state = (hours[h.toString()] as? JsonPrimitive)?.contentOrNull
            val (a, b) = when (state) {
                "no" -> 1 to 1
                "first" -> 1 to 0
                "second" -> 0 to 1
                "maybe" -> 2 to 2
                "mfirst" -> 2 to 0
                "msecond" -> 0 to 2
                else -> 0 to 0
            }
            slots[(h - 1) * 2] = a
            slots[(h - 1) * 2 + 1] = b
        }
        return slots
    }

    private fun slotsToText(slots: IntArray): String {
        val sb = StringBuilder()
        var i = 0
        while (i < slots.size) {
            val s = slots[i]
            if (s == 0) { i++; continue }
            var j = i
            while (j < slots.size && slots[j] == s) j++
            val label = if (s == 1) "немає світла" else "можливе відключення"
            sb.append("${fmt(i * 30)}–${fmt(j * 30)}  $label\n")
            i = j
        }
        return if (sb.isEmpty()) "відключень немає" else sb.toString().trimEnd()
    }

    // true = світла немає (хоча б в одній із черг будинку)
    private fun daySlots(dayObj: JsonObject?, queues: List<String>): BooleanArray {
        val per = queues.mapNotNull { q -> (dayObj?.get(q) as? JsonObject)?.let { toSlots(it) } }
        return BooleanArray(48) { i -> per.any { it[i] == 1 } }
    }

    private fun sameDay(ts: Long, now: Calendar): Boolean {
        val c = Calendar.getInstance(KYIV)
        c.timeInMillis = ts * 1000
        return c.get(Calendar.YEAR) == now.get(Calendar.YEAR) &&
            c.get(Calendar.DAY_OF_YEAR) == now.get(Calendar.DAY_OF_YEAR)
    }

    private fun evaluate(house: JsonObject?, days: JsonObject?): PowerStatus {
        if (house == null) return PowerStatus(null, "Будинок не знайдено")

        // Аварійне відключення
        if (house.str("start_date").isNotEmpty()) {
            val end = house.str("end_date")
            return PowerStatus(false, if (end.isNotEmpty()) "Відключення до $end" else "Аварійне відключення")
        }

        val queues = (house["sub_type_reason"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
        if (queues.isEmpty()) return PowerStatus(true, "Відключень за графіком немає")
        if (days == null) return PowerStatus(null, "Графік недоступний")

        val keys = days.keys.mapNotNull { it.toLongOrNull() }.sorted()
        val now = Calendar.getInstance(KYIV)
        val idx = keys.indexOfFirst { sameDay(it, now) }
        if (idx < 0) return PowerStatus(null, "Немає графіка на сьогодні")
        val todayObj = days[keys[idx].toString()] as? JsonObject
            ?: return PowerStatus(null, "Немає графіка на сьогодні")

        val timeline = daySlots(todayObj, queues).toMutableList()
        keys.getOrNull(idx + 1)?.let {
            timeline += daySlots(days[it.toString()] as? JsonObject, queues).toList()
        }

        val nowSlot = now.get(Calendar.HOUR_OF_DAY) * 2 + if (now.get(Calendar.MINUTE) >= 30) 1 else 0
        val off = timeline[nowSlot]
        var j = nowSlot + 1
        while (j < timeline.size && timeline[j] == off) j++
        val change = if (j < timeline.size) {
            fmt(j * 30 % 1440) + if (j >= 48) " (завтра)" else ""
        } else null

        val note = if (off) {
            if (change != null) "Світло з'явиться о $change" else "Час повернення невідомий"
        } else {
            if (change != null) "Наступне відключення о $change" else "Відключень не заплановано"
        }
        return PowerStatus(!off, note)
    }
}
