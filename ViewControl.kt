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

object ViewControl : IAddressService {
    private const val TAG = "ViewControl"

    private val addressFlow = MutableStateFlow<List<Address>>(emptyList())
    private val statusFlow = MutableStateFlow<Map<Address, PowerStatus>>(emptyMap())
    private val detek = DetekClient()

    // Текст для вікна діагностики (null = вікно закрите)
    val debugInfo = MutableStateFlow<String?>(null)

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

    private fun showDebug(city: String, street: String, note: String) {
        debugInfo.value = "Місто: $city\n" +
            "Вулиця: $street\n" +
            "Запит: ${Utils.addressToUrl(Address(city = city, street = street))}\n\n" +
            "$note\n\n" +
            "Відповідь сервера:\n${detek.lastResponse}"
    }

    override fun readAddresses(context: Context) {
        val app = context.applicationContext
        appContext = app
        addressFlow.value = Utils.loadAddresses(app)

        // кеш лежить у cacheDir, щоб його не сприйняли за збережену адресу
        val cacheFile = File(app.cacheDir, "streets_cache.txt")
        var lastError = ""
        var loaded = false

        for (attempt in 1..2) {
            try {
                val html = DetekClient.getHtml()
                csrf = DetekClient.parseCsrf(html)
                val raw = DetekClient.parseAddressList(html)
                if (raw.isEmpty()) {
                    lastError = "На сторінці немає списку вулиць (розмір ${html.length}).\n" +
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
                lastError = e.message ?: e.toString()
            }
            if (attempt < 2) Thread.sleep(1500)
        }

        if (loaded) return

        // сайт не віддав список: пробуємо збережену копію
        try {
            if (cacheFile.exists()) {
                data = Json.parseToJsonElement(cacheFile.readText()).jsonObject
                toast("Сайт недоступний, використано збережений список міст")
                return
            }
        } catch (e: Exception) {
            Log.e(TAG, "Cache read failed", e)
        }
        debugInfo.value = "Не вдалося завантажити міста.\n\n$lastError"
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

    override fun getStatuses(): StateFlow<Map<Address, PowerStatus>> = statusFlow

    override suspend fun refreshStatuses() {
        withContext(Dispatchers.IO) {
            try {
                statusFlow.value = PowerChecker.check(addressFlow.value)
            } catch (e: Exception) {
                Log.e(TAG, "Status refresh failed", e)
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
