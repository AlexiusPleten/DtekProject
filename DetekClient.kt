package com.example.dtek.internet

import androidx.annotation.WorkerThread
import com.example.dtek.utils.Utils
import com.example.dtek.model.Address
import java.net.HttpURLConnection
import java.net.URL

class DetekClient : IDetekClient {
    companion object {
        const val ENDPOINT = "https://www.dtek-oem.com.ua/ua/ajax"
        const val PAGE = "https://www.dtek-oem.com.ua/ua/shutdowns"
        const val TAG = "----------DTEC----------"
        private const val UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36"

        private fun getHtml(): String {
            val c = URL(PAGE).openConnection() as HttpURLConnection
            return try {
                c.connectTimeout = 10000
                c.readTimeout = 15000
                c.requestMethod = "GET"
                c.setRequestProperty("User-Agent", UA)
                c.inputStream.bufferedReader().use { it.readText() }
            } finally {
                c.disconnect()
            }
        }

        fun getAddressList(): String {
            val html = getHtml()
            val meta = "DisconSchedule.streets = "
            val pos = html.indexOf(meta)
            if (pos < 0) return ""
            val start = pos + meta.length
            val end = listOf(html.indexOf('\n', start), html.indexOf("</script>", start))
                .filter { it > start }.minOrNull() ?: return ""
            return html.substring(start, end).trim().trimEnd(';')
        }
    }

    override fun request(csrf: String, address: Address): String {
        val connection = URL(ENDPOINT).openConnection() as HttpURLConnection
        return try {
            connection.apply {
                connectTimeout = 10000
                readTimeout = 15000
                requestMethod = "POST"
                doInput = true
                doOutput = true
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                setRequestProperty("X-CSRF-Token", csrf)
                setRequestProperty("X-Requested-With", "XMLHttpRequest")
                setRequestProperty("Referer", PAGE)
                setRequestProperty("User-Agent", UA)
            }
            connection.outputStream.writer().use {
                it.write(Utils.addressToUrl(address))
                it.flush()
            }
            android.util.Log.d(TAG, "Response Code: ${connection.responseCode}")
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return ""
            connection.inputStream.bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Request failed", e)
            ""
        } finally {
            connection.disconnect()
        }
    }

    @WorkerThread
    fun requestCSRF(): String = getCSRFToken(getHtml())

    private fun getCSRFToken(html: String): String {
        val meta = "<meta name=\"csrf-token\" content=\""
        val pos = html.lastIndexOf(meta)
        if (pos < 0) return ""
        val start = pos + meta.length
        val end = html.indexOf('"', start)
        return if (end > start) html.substring(start, end) else ""
    }
}
