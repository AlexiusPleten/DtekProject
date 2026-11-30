package com.example.dtek.model

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.example.dtek.internet.DetekClient
import com.example.dtek.utils.Utils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.util.Calendar
import java.util.TimeZone

object ViewControl : IAddressService {
    private const val TAG = "ViewControl"

    private val addressFlow = MutableStateFlow<List<Address>>(emptyList())
    private val detek = DetekClient()

    // Текст для вікна (null = вікно закрите)
    val debugInfo = MutableStateFlow<String?>(null)

    @Volatile private var csrf: String = ""
    @Volatile private var data: JsonObject = JsonObject(emptyMap())
    @Volatile private var appContext: Context? = null
    @Volatile private var pageHtml: String = ""

    fun prepareForRequest() {}

    private fun toast(msg: String) {
        val c = appContext ?: return
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(c, msg, Toast.LENGTH_LONG).show()
        }
    }

    private fun showDebug(city: String, street: String, note: String) {
        debugInfo.value = "Місто: $city\n" +
            "Вулиця: $street\n" +
            "Запит: ${Utils.addressToUrl(Address(city = city, street = street))}\n\n" +
            "$note\n\n" +
            "Відповідь сервера:\n${detek.lastResponse}"
    }

    private fun readAddressesFromFiles(context: Context): List<Address> {
        val result = mutableListOf<Address>()
        Utils.getFiles(context)?.forEach { file ->
            if (Utils.checkFileExtensionForJson(file)) {
                try {
                    result.add(Utils.fromJsonToObject(Utils.readFromFile(context, file)))
                } catch (e: Exception) {
                    Log.e(TAG, "Bad file $file", e)
                }
            }
        }
        return result
    }

    override fun readAddresses(context: Context) {
        val app = context.applicationContext
        appContext = app
        addressFlow.value = readAddressesFromFiles(app)
        try {
            val html = DetekClient.getHtml()
            pageHtml = html
            csrf = DetekClient.parseCsrf(html)
            data = Json.parseToJsonElement(DetekClient.parseAddressList(html)).jsonObject
        } catch (e: Exception) {
            Log.e(TAG, "Cannot load cities", e)
            toast("Не вдалося завантажити міста: ${e.message}")
        }
    }

    override fun getCities(): List<String> = data.keys.toList()

    override fun getStreets(city: String): List<String> =
        when (val el = data[city]) {
            is JsonArray -> el.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            is JsonObject -> el.keys.toList()
            else -> emptyList()
        }

    private fun refreshCsrf() {
        csrf = DetekClient.parseCsrf(DetekClient.getHtml())
    }

    override suspend fun getBuildings(city: String, street: String): List<String> =
        withContext(Dispatchers.IO) {
            try {
                if (csrf.isEmpty()) refreshCsrf()
                val address = Address(city = city, street = street)
                var resp = detek.request(csrf, address)
                if (resp.isEmpty()) {
                    refreshCsrf()
                    resp = detek.request(csrf, address)
                }
                if (resp.isEmpty()) {
                    showDebug(city, street, "Сервер не повернув тіло відповіді.")
                    return@withContext emptyList()
                }
                val result = when (val d = Json.parseToJsonElement(resp).jsonObject["data"]) {
                    is JsonObject -> d.keys.toList()
                    is JsonArray -> d.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    else -> emptyList()
                }
                if (result.isEmpty()) {
                    showDebug(city, street, "Відповідь отримано, але список будинків порожній.")
                }
                result
            } catch (e: Exception) {
                Log.e(TAG, "Buildings failed", e)
                showDebug(city, street, "Помилка: ${e.message}")
                emptyList()
            }
        }

    // ---------- Графік відключень ----------

    private fun JsonObject.str(key: String): String =
        (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun fmtTime(minutes: Int) = "%02d:%02d".format(minutes / 60, minutes % 60)

    // 0 = світло є, 1 = немає, 2 = можливо немає. 48 слотів по 30 хв.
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
            sb.append("  ${fmtTime(i * 30)}–${fmtTime(j * 30)}  $label\n")
            i = j
        }
        return if (sb.isEmpty()) "  відключень немає\n" else sb.toString()
    }

    private fun buildSchedule(address: Address, house: JsonObject?): String {
        val sb = StringBuilder()
        sb.append("${address.city}, ${address.street}, ${address.num}\n")

        if (house == null) {
            sb.append("\nБудинок не знайдено. Додайте адресу ще раз і виберіть номер будинку.")
            return sb.toString()
        }

        val start = house.str("start_date")
        val end = house.str("end_date")
        if (start.isNotEmpty() || end.isNotEmpty()) {
            sb.append("\nПоточне відключення: $start — $end ${house.str("type")}\n")
        } else {
            sb.append("\nЗараз аварійних відключень немає.\n")
        }

        val queues = (house["sub_type_reason"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
        if (queues.isEmpty()) {
            sb.append("\nЧергу для цього будинку не визначено.")
            return sb.toString()
        }
        sb.append("Черги будинку: " + queues.joinToString(", ") { it.removePrefix("GPV") } + "\n")

        val days = try {
            (Json.parseToJsonElement(DetekClient.parseVar(pageHtml, "fact")).jsonObject["data"]) as? JsonObject
        } catch (e: Exception) {
            null
        }
        if (days == null || days.isEmpty()) {
            sb.append("\nГрафік на сторінці не знайдено.")
            return sb.toString()
        }

        val dayNames = arrayOf("Нд", "Пн", "Вт", "Ср", "Чт", "Пт", "Сб")
        for (key in days.keys.sortedBy { it.toLongOrNull() ?: 0L }) {
            val ts = key.toLongOrNull() ?: continue
            val cal = Calendar.getInstance(TimeZone.getTimeZone("Europe/Kiev"))
            cal.timeInMillis = ts * 1000
            val title = "${dayNames[cal.get(Calendar.DAY_OF_WEEK) - 1]} " +
                "%02d.%02d".format(cal.get(Calendar.DAY_OF_MONTH), cal.get(Calendar.MONTH) + 1)
            val dayObj = days[key] as? JsonObject ?: continue
            for (q in queues) {
                val hours = dayObj[q] as? JsonObject ?: continue
                sb.append("\n$title, черга ${q.removePrefix("GPV")}:\n")
                sb.append(slotsToText(toSlots(hours)))
            }
        }
        return sb.toString()
    }

    override suspend fun showInfo(address: Address) {
        withContext(Dispatchers.IO) {
            try {
                // свіжі дані графіка
                try {
                    pageHtml = DetekClient.getHtml()
                } catch (e: Exception) {
                    Log.e(TAG, "Page refresh failed", e)
                }
                if (csrf.isEmpty()) refreshCsrf()
                var resp = detek.request(csrf, address)
                if (resp.isEmpty()) {
                    refreshCsrf()
                    resp = detek.request(csrf, address)
                }
                if (resp.isEmpty()) {
                    showDebug(address.city, address.street, "Порожня відповідь сервера.")
                    return@withContext
                }
                val root = Json.parseToJsonElement(resp).jsonObject
                val house = (root["data"] as? JsonObject)?.get(address.num) as? JsonObject
                debugInfo.value = buildSchedule(address, house)
            } catch (e: Exception) {
                Log.e(TAG, "showInfo failed", e)
                showDebug(address.city, address.street, "Помилка: ${e.message}")
            }
        }
    }

    override fun getAddresses(): StateFlow<List<Address>> = addressFlow

    override fun removeAddress(context: Context, address: Address) {
        addressFlow.update { it - address }
        val app = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            Utils.removeFile(app, Utils.fileNameFor(address))
        }
    }

    override fun addAddress(context: Context, address: Address) {
        if (addressFlow.value.contains(address)) return
        addressFlow.update { it + address }
        val app = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                Utils.toJsonFile(app, Utils.fileNameFor(address), address)
            } catch (e: Exception) {
                Log.e(TAG, "Save failed", e)
            }
        }
    }
}
