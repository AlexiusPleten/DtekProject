package com.example.dtek.model

import android.content.Context
import android.util.Log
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

    @Volatile private var csrf: String = ""
    @Volatile private var data: JsonObject = JsonObject(emptyMap())

    fun prepareForRequest() {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                csrf = detek.requestCSRF()
            } catch (e: Exception) {
                Log.e(TAG, "CSRF failed", e)
            }
        }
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
        addressFlow.value = readAddressesFromFiles(app)
        try {
            data = Json.parseToJsonElement(DetekClient.getAddressList()).jsonObject
        } catch (e: Exception) {
            Log.e(TAG, "Cannot load cities", e)
        }
    }

    override fun getCities(): List<String> = data.keys.toList()

    override fun getStreets(city: String): List<String> =
        when (val el = data[city]) {
            is JsonArray -> el.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            is JsonObject -> el.keys.toList()
            else -> emptyList()
        }

    override suspend fun getBuildings(city: String, street: String): List<String> =
        withContext(Dispatchers.IO) {
            try {
                if (csrf.isEmpty()) csrf = detek.requestCSRF()
                val resp = detek.request(csrf, Address(city = city, street = street))
                if (resp.isEmpty()) return@withContext emptyList()
                when (val d = Json.parseToJsonElement(resp).jsonObject["data"]) {
                    is JsonObject -> d.keys.toList()
                    is JsonArray -> d.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    else -> emptyList()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Buildings failed", e)
                emptyList()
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
