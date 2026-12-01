package com.example.dtek.work

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.dtek.MainActivity
import com.example.dtek.model.Address
import com.example.dtek.model.PowerChecker
import com.example.dtek.utils.Utils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class PowerWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            PowerMonitor.checkAndNotify(applicationContext)
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }
}

object PowerMonitor {
    private val lock = Any()

    // Перевіряє стан світла й сповіщає, якщо він змінився з минулої перевірки
    fun checkAndNotify(app: Context) {
        synchronized(lock) {
            val addresses = Utils.loadAddresses(app)
            if (addresses.isEmpty()) return@synchronized

            val statuses = PowerChecker.check(addresses)
            val prefs = app.getSharedPreferences("power_state", Context.MODE_PRIVATE)
            val editor = prefs.edit()
            for ((address, status) in statuses) {
                val on = status.isOn ?: continue
                val key = Utils.fileNameFor(address)
                val previous = if (prefs.contains(key)) prefs.getBoolean(key, on) else null
                if (previous != null && previous != on) {
                    Notifier.notifyChange(app, address, on, status.note)
                }
                editor.putBoolean(key, on)
            }
            editor.apply()
        }
    }
}

object Notifier {
    private const val CHANNEL = "power"
    private const val SERVICE_CHANNEL = "power_service"
    const val SERVICE_ID = 1001

    private fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Світло", NotificationManager.IMPORTANCE_HIGH)
            )
            nm.createNotificationChannel(
                NotificationChannel(SERVICE_CHANNEL, "Моніторинг", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun openApp(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    // Постійне сповіщення, яке вимагає Android для фонового сервісу
    fun serviceNotification(context: Context): Notification {
        ensureChannels(context)
        return NotificationCompat.Builder(context, SERVICE_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Моніторинг світла")
            .setContentText("Перевірка кожні кілька хвилин")
            .setOngoing(true)
            .setContentIntent(openApp(context))
            .build()
    }

    fun notifyChange(context: Context, address: Address, on: Boolean, note: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) return

        ensureChannels(context)
        val nm = context.getSystemService(NotificationManager::class.java)

        val title = if (on) "Світло з'явилося" else "Світло зникло"
        val where = listOf(address.street, address.num).filter { it.isNotEmpty() }.joinToString(", ")
        val text = if (note.isNotEmpty()) "$where. $note" else where

        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(openApp(context))
            .build()
        nm.notify(Utils.fileNameFor(address).hashCode(), notification)
    }
}
