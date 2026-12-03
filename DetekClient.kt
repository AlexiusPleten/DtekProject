package com.example.dtek.internet

import androidx.annotation.WorkerThread
import com.example.dtek.utils.Utils
import com.example.dtek.model.Address
import java.io.File
import java.io.IOException
import java.net.CookieHandler
import java.net.CookieManager
import java.net.HttpURLConnection
import java.net.URL

class DetekClient : IDetekClient {
    companion object {
        const val ENDPOINT = "https://www.dtek-oem.com.ua/ua/ajax"
        const val PAGE = "https://www.dtek-oem.com.ua/ua/shutdowns"
        const val TAG = "----------DTEC----------"
        private const val UA =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36"

        private const val PAGE_TTL_MS = 30 * 60 * 1000L
        private const val BLOCK_BACKOFF_MS = 30 * 60 * 1000L

        // Остання помилка мережі (для кнопки помилок)
        @Volatile var lastFailure: String = ""

        @Volatile private var cacheDir: File? = null
        private var pageCache: String = ""
        private var pageTime: Long = 0L
        private var blockedUntil: Long = 0L

        init {
            // зберігаємо cookies між запитами (сесія + CSRF)
            if (CookieHandler.getDefault() == null) {
                CookieHandler.setDefault(CookieManager())
            }
        }

        fun setCacheDir(dir: File) {
            cacheDir = dir
        }

        private fun cacheFile(): File? = cacheDir?.let { File(it, "page_cache.html") }

        private fun loadDisk() {
            try {
                val f = cacheFile() ?: return
                if (f.exists()) {
                    pageCache = f.readText()
                    pageTime = f.lastModified()
                }
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Page cache read failed", e)
            }
        }

        private fun saveDisk(html: String) {
            try {
                cacheFile()?.writeText(html)
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Page cache write failed", e)
            }
        }

        // Сторінка з кешем: не частіше разу на 30 хв, після 403 пауза 30 хв
        @Synchronized
        fun getPage(forceFresh: Boolean = false): String {
            val now = System.currentTimeMillis()
            if (pageCache.isEmpty()) loadDisk()

            val fresh = pageCache.isNotEmpty() && now - pageTime < PAGE_TTL_MS
            if (fresh && !forceFresh) return pageCache

            if (now < blockedUntil) {
                if (pageCache.isNotEmpty()) return pageCache
                throw IOException("Сайт тимчасово блокує запити, спробуйте пізніше")
            }

            return try {
                val html = getHtml()
                pageCache = html
                pageTime = now
                saveDisk(html)
                html
            } catch (e: Exception) {
                lastFailure = "Сторінка: ${e.message}"
                if (e.message?.startsWith("HTTP 403") == true) {
                    blockedUntil = now + BLOCK_BACKOFF_MS
                }
                if (pageCache.isNotEmpty()) pageCache else throw e
            }
        }

        fun getHtml(): String {
            val c = URL(PAGE).openConnection() as HttpURLConnection
            return try {
                c.connectTimeout = 10000
                c.readTimeout = 15000
                c.requestMethod = "GET"
                c.setRequestProperty("User-Agent", UA)
                c.setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
                c.setRequestProperty("Accept-Language", "uk-UA,uk;q=0.9")
                c.setRequestProperty("Upgrade-Insecure-Requests", "1")
                val code = c.responseCode
                val stream = if (code in 200..299) c.inputStream else c.errorStream
                val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (code !in 200..299) {
                    throw IOException("HTTP $code: " + body.take(200).replace('\n', ' '))
                }
                body
            } finally {
                c.disconnect()
            }
        }

        // Повертає JSON-текст змінної DisconSchedule.<name> зі сторінки
        fun parseVar(html: String, name: String): String {
            val meta = "DisconSchedule.$name = "
            val pos = html.indexOf(meta)
            if (pos < 0) return ""
            var start = pos + meta.length
            while (start < html.length && html[start].isWhitespace()) start++
            if (start >= html.length) return ""

            val open = html[start]
            if (open != '{' && open != '[') {
                val end = listOf(html.indexOf('\n', start), html.indexOf("</script>", start))
                    .filter { it > start }.minOrNull() ?: return ""
                return html.substring(start, end).trim().trimEnd(';')
            }

            // вирізаємо JSON за парними дужками
            var depth = 0
            var inStr = false
            var esc = false
            for (i in start until html.length) {
                val ch = html[i]
                if (inStr) {
                    if (esc) esc = false
                    else if (ch == '\\') esc = true
                    else if (ch == '"') inStr = false
                } else when (ch) {
                    '"' -> inStr = true
                    '{', '[' -> depth++
                    '}', ']' -> {
                        depth--
                        if (depth == 0) return html.substring(start, i + 1)
                    }
                }
            }
            return ""
        }

        fun parseAddressList(html: String): String = parseVar(html, "streets")

        fun parseCsrf(html: String): String {
            val meta = "<meta name=\"csrf-token\" content=\""
            val pos = html.lastIndexOf(meta)
            if (pos < 0) return ""
            val start = pos + meta.length
            val end = html.indexOf('"', start)
            return if (end > start) html.substring(start, end) else ""
        }
    }

    @Volatile
    var lastResponse: String = ""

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
                setRequestProperty("Accept", "application/json, text/javascript, */*; q=0.01")
                setRequestProperty("X-CSRF-Token", csrf)
                setRequestProperty("X-Requested-With", "XMLHttpRequest")
                setRequestProperty("Origin", "https://www.dtek-oem.com.ua")
                setRequestProperty("Referer", PAGE)
                setRequestProperty("User-Agent", UA)
            }
            connection.outputStream.writer().use {
                it.write(Utils.addressToUrl(address))
                it.flush()
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
            lastResponse = "HTTP $code: " + body.take(2000)
            android.util.Log.d(TAG, lastResponse)
            if (code != HttpURLConnection.HTTP_OK) {
                lastFailure = "Запит адреси: HTTP $code"
                ""
            } else body
        } catch (e: Exception) {
            lastResponse = "Помилка: ${e.message}"
            lastFailure = "Запит адреси: ${e.message}"
            android.util.Log.e(TAG, "Request failed", e)
            ""
        } finally {
            connection.disconnect()
        }
    }

    @WorkerThread
    fun requestCSRF(): String = parseCsrf(getPage())
}
