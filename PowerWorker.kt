package com.example.dtek.work

import android.Manifest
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
            val app = applicationContext
            val addresses = Utils.loadAddresses(app)
            if (addresses.isEmpty()) return@withContext Result.success()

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
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }
}

object Notifier {
    private const val CHANNEL = "power"

    fun notifyChange(context: Context, address: Address, on: Boolean, note: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) return

        val nm = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Світло", NotificationManager.IMPORTANCE_HIGH)
            )
        }

        val title = if (on) "Світло з'явилося" else "Світло зникло"
        val where = listOf(address.street, address.num).filter { it.isNotEmpty() }.joinToString(", ")
        val text = if (note.isNotEmpty()) "$where. $note" else where

        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        nm.notify(Utils.fileNameFor(address).hashCode(), notification)
    }
}
