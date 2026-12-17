package com.example.omniprint.sharing

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.omniprint.OmniPrintApplication

/**
 * Foreground service keeping shared LAN printer hosting alive when user backgrounds the app.
 */
class PrinterSharingForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            OmniPrintApplication.container(applicationContext).sharingServer.stopSharing()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val printerName = intent?.getStringExtra(EXTRA_PRINTER_NAME) ?: "Shared Printer"
        val endpoint = intent?.getStringExtra(EXTRA_ENDPOINT) ?: "LAN"
        val notification = buildNotification(printerName, endpoint)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        return START_STICKY
    }

    private fun buildNotification(printerName: String, endpoint: String): Notification {
        val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Printer Sharing",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Active local network printer sharing server"
            }
            mgr.createNotificationChannel(channel)
        }

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, PrinterSharingForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Sharing $printerName")
            .setContentText("Accepting LAN print jobs at $endpoint")
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "Stop Sharing", stopIntent)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "omniprint_sharing"
        private const val NOTIFICATION_ID = 7012
        const val ACTION_STOP = "com.example.omniprint.sharing.STOP"
        const val EXTRA_PRINTER_NAME = "printer_name"
        const val EXTRA_ENDPOINT = "endpoint"

        fun start(context: Context, printerName: String, endpoint: String) {
            val intent = Intent(context, PrinterSharingForegroundService::class.java)
                .putExtra(EXTRA_PRINTER_NAME, printerName)
                .putExtra(EXTRA_ENDPOINT, endpoint)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, PrinterSharingForegroundService::class.java).setAction(ACTION_STOP)
            runCatching { context.startService(intent) }
        }
    }
}
