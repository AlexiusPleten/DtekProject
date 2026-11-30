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

object ViewControl : IAddressService {
    private const val TAG = "ViewControl"

    private val addressFlow = MutableStateFlow<List<Address>>(emptyList())
    private val detek = DetekClient()

    // Текст для вікна діагностики (null = вікно закрите)
    val debugInfo = MutableStateFlow<String?>(null)

    @Volatile private var csrf: String = ""
    @Volatile private var data: JsonObject = JsonObject(emptyMap())
    @Volatile private var appContext: Context? = null
    @Volatile private var pageHtml: String = ""

    private fun snippet(name: String, n: Int = 1500): String {
        val key = "DisconSchedule.$name = "
        val p = pageHtml.indexOf(key)
        return if (p < 0) "$name: не знайдено" else "$name: " + pageHtml.substring(p + key.length).take(n)
    }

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

    override suspend fun showInfo(address: Address) {
        withContext(Dispatchers.IO) {
            try {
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
                val house = (root["data"] as? JsonObject)?.get(address.num)
                val vars = Regex("DisconSchedule\\.(\\w+)\\s*=")
                    .findAll(pageHtml).map { it.groupValues[1] }.distinct().toList()
                debugInfo.value = "Адреса: ${address.city}, ${address.street}, ${address.num}\n\n" +
                    "Дані для будинку:\n${house ?: "не знайдено"}\n\n" +
                    "Змінні на сторінці: $vars\n\n" +
                    snippet("fact") + "\n\n" + snippet("preset")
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
