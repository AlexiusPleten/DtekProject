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

object PowerChecker {
    private val KYIV = TimeZone.getTimeZone("Europe/Kiev")

    // Блокуюча функція: викликати з фонового потоку
    fun check(addresses: List<Address>): Map<Address, PowerStatus> {
        val targets = addresses.filter { it.num.isNotEmpty() }
        if (targets.isEmpty()) return emptyMap()

        val html = try {
            DetekClient.getHtml()
        } catch (e: Exception) {
            return targets.associateWith { PowerStatus(null, "Немає зв'язку з сайтом") }
        }
        val csrf = DetekClient.parseCsrf(html)
        val days = parseFact(html)
        val client = DetekClient()
        val cache = HashMap<String, JsonObject?>()
        val result = LinkedHashMap<Address, PowerStatus>()

        for (a in targets) {
            val key = a.city + "|" + a.street
            if (!cache.containsKey(key)) {
                val resp = client.request(csrf, Address(city = a.city, street = a.street))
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

    private fun parseVar(html: String, name: String): String {
        val meta = "DisconSchedule.$name = "
        val pos = html.indexOf(meta)
        if (pos < 0) return ""
        val start = pos + meta.length
        val end = listOf(html.indexOf('\n', start), html.indexOf("</script>", start))
            .filter { it > start }.minOrNull() ?: return ""
        return html.substring(start, end).trim().trimEnd(';')
    }

    private fun parseFact(html: String): JsonObject? = try {
        Json.parseToJsonElement(parseVar(html, "fact")).jsonObject["data"] as? JsonObject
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
