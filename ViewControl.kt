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
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object ViewControl : IAddressService {
    private const val TAG = "ViewControl"

    private val addressFlow = MutableStateFlow<List<Address>>(emptyList())
    private val statusFlow = MutableStateFlow<Map<Address, PowerStatus>>(emptyMap())
    private val detek = DetekClient()

    // Остання помилка (null = помилок не було)
    val lastError = MutableStateFlow<String?>(null)

    @Volatile private var csrf: String = ""
    @Volatile private var data: JsonObject = JsonObject(emptyMap())
    @Volatile private var appContext: Context? = null

    fun prepareForRequest() {}

    private fun toast(msg: String) {
        val c = appContext ?: return
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(c, msg, Toast.LENGTH_LONG).show()
        }
    }

    // Записує помилку для кнопки ⚠; silent = без повідомлення на екрані
    private fun reportError(note: String, silent: Boolean = false) {
        val time = SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.getDefault()).format(Date())
        lastError.value = "$time\n\n$note"
        if (!silent) toast("Сталася помилка. Деталі: кнопка ⚠ внизу ліворуч")
    }

    private fun showDebug(city: String, street: String, note: String) {
        val response = detek.lastResponse
        reportError(
            "Місто: $city\nВулиця: $street\n\n$note" +
                if (response.isNotEmpty()) "\n\nВідповідь сервера:\n$response" else ""
        )
    }

    override fun readAddresses(context: Context) {
        val app = context.applicationContext
        appContext = app
        DetekClient.setCacheDir(app.cacheDir)
        addressFlow.value = Utils.loadAddresses(app)

        // кеш міст лежить у cacheDir, щоб його не сприйняли за збережену адресу
        val cacheFile = File(app.cacheDir, "streets_cache.txt")
        var lastErr = ""
        var loaded = false

        for (attempt in 1..2) {
            try {
                val html = DetekClient.getPage()
                csrf = DetekClient.parseCsrf(html)
                val raw = DetekClient.parseAddressList(html)
                if (raw.isEmpty()) {
                    lastErr = "На сторінці немає списку вулиць (розмір ${html.length}).\n" +
                        "Початок сторінки: " + html.take(300).replace('\n', ' ')
                } else {
                    data = Json.parseToJsonElement(raw).jsonObject
                    try {
                        cacheFile.writeText(raw)
                    } catch (e: Exception) {
                        Log.e(TAG, "Cache write failed", e)
                    }
                    loaded = true
                    break
                }
            } catch (e: Exception) {
                Log.e(TAG, "Cannot load cities (attempt $attempt)", e)
                lastErr = e.message ?: e.toString()
            }
            if (attempt < 2) Thread.sleep(1500)
        }

        if (loaded) return

        // сайт не віддав список: пробуємо збережену копію
        try {
            if (cacheFile.exists()) {
                data = Json.parseToJsonElement(cacheFile.readText()).jsonObject
                reportError("Сайт недоступний, використано збережений список міст.\n\n$lastErr")
                return
            }
        } catch (e: Exception) {
            Log.e(TAG, "Cache read failed", e)
        }
        reportError("Не вдалося завантажити міста.\n\n$lastErr")
    }

    override fun getCities(): List<String> = data.keys.toList()

    override fun getStreets(city: String): List<String> =
        when (val el = data[city]) {
            is JsonArray -> el.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            is JsonObject -> el.keys.toList()
            else -> emptyList()
        }

    private fun refreshCsrf() {
        csrf = DetekClient.parseCsrf(DetekClient.getPage(true))
    }

    override suspend fun getBuildings(city: String, street: String): List<String> =
        withContext(Dispatchers.IO) {
            try {
                detek.lastResponse = ""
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

    override fun getStatuses(): StateFlow<Map<Address, PowerStatus>> = statusFlow

    override suspend fun refreshStatuses() {
        withContext(Dispatchers.IO) {
            try {
                val result = PowerChecker.check(addressFlow.value)
                statusFlow.value = result
                val unknown = result.filter { it.value.isOn == null }
                if (unknown.isNotEmpty()) {
                    val details = unknown.entries.joinToString("\n") {
                        "${it.key.street}, ${it.key.num}: ${it.value.note}"
                    }
                    val failure = DetekClient.lastFailure
                    reportError(
                        "Не вдалося визначити стан світла.\n\n$details" +
                            if (failure.isNotEmpty()) "\n\nОстання помилка мережі: $failure" else "",
                        silent = true
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Status refresh failed", e)
                reportError("Помилка оновлення стану: ${e.message}", silent = true)
            }
        }
    }

    override suspend fun loadSchedule(address: Address): ScheduleResult =
        withContext(Dispatchers.IO) {
            try {
                val result = PowerChecker.loadSchedule(address)
                if (result.error != null) {
                    reportError(
                        "Графік для ${address.street}, ${address.num}:\n${result.error}",
                        silent = true
                    )
                }
                result
            } catch (e: Exception) {
                Log.e(TAG, "Schedule failed", e)
                reportError("Графік для ${address.street}, ${address.num}: ${e.message}", silent = true)
                ScheduleResult(error = e.message ?: e.toString())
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
