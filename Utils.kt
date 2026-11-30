package com.example.dtek.utils

import android.content.Context
import com.example.dtek.model.Address
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

class Utils {
    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun fileNameFor(address: Address): String =
            "addr_" + (address.city + "|" + address.street + "|" + address.num).hashCode()

        fun toJsonFile(context: Context, name: String, address: Address) {
            File(context.filesDir, "$name.json").writeText(json.encodeToString(address))
        }

        fun getFiles(context: Context): Set<String>? =
            context.filesDir.listFiles()
                ?.filter { it.isFile }
                ?.map { it.name }
                ?.toSet()

        fun readFromFile(context: Context, fileName: String): String =
            File(context.filesDir, fileName).readText()

        fun fromJsonToObject(text: String): Address =
            json.decodeFromString<Address>(text)

        fun checkFileExtensionForJson(fileName: String): Boolean =
            File(fileName).extension == "json"

        // Усі збережені адреси
        fun loadAddresses(context: Context): List<Address> {
            val app = context.applicationContext
            return getFiles(app).orEmpty()
                .filter { checkFileExtensionForJson(it) }
                .mapNotNull {
                    try {
                        fromJsonToObject(readFromFile(app, it))
                    } catch (e: Exception) {
                        null
                    }
                }
        }

        fun removeFile(context: Context, name: String) {
            val file = File(context.filesDir, "$name.json")
            if (file.exists()) file.delete()
        }

        fun addressToUrl(address: Address): String {
            val enc = StandardCharsets.UTF_8.toString()
            return "method=getHomeNum" +
                "&data%5B0%5D%5Bname%5D=city&data%5B0%5D%5Bvalue%5D=" + URLEncoder.encode(address.city, enc) +
                "&data%5B1%5D%5Bname%5D=street&data%5B1%5D%5Bvalue%5D=" + URLEncoder.encode(address.street, enc)
        }
    }
}
