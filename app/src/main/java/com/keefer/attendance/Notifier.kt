package com.keefer.attendance

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.keefer.attendance.data.AppDatabase
import com.keefer.attendance.data.AttendanceStatus
import com.keefer.attendance.data.Occurrence
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

object Notifier {
    const val CHANNEL = "attendance"
    const val SUMMARY_CHANNEL = "summary"
    const val ACTION_YES = "com.keefer.attendance.YES"
    const val ACTION_NO = "com.keefer.attendance.NO"
    const val ACTION_REVIEW = "com.keefer.attendance.REVIEW"
    const val EXTRA_ID = "occurrenceId"

    /** Tapping a notification opens the app straight on that screen. */
    private fun openApp(ctx: Context, screen: String, code: Int): PendingIntent = PendingIntent.getActivity(
        ctx, code,
        Intent(ctx, MainActivity::class.java).putExtra("screen", screen)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    fun createChannel(ctx: Context) {
        val ch = NotificationChannel(CHANNEL, "Class attendance", NotificationManager.IMPORTANCE_HIGH)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(ch)
        nm.createNotificationChannel(NotificationChannel(SUMMARY_CHANNEL, "Morning summary", NotificationManager.IMPORTANCE_DEFAULT))
    }

    /** "Did you attend <class>?" with Yes / No buttons right on the notification. */
    @SuppressLint("MissingPermission")
    fun show(ctx: Context, o: Occurrence) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return

        fun action(act: String, offset: Int): PendingIntent = PendingIntent.getBroadcast(
            ctx, (o.id * 3 + offset).toInt(),
            Intent(ctx, AttendanceActionReceiver::class.java).setAction(act).putExtra(EXTRA_ID, o.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val open = openApp(ctx, "confirm", 100)
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_my_calendar)
            .setContentTitle("Did you attend?")
            .setContentText("${o.title} · ${o.startTime}–${o.endTime}")
            .setContentIntent(open)
            .setAutoCancel(true)
            .addAction(0, "Yes", action(ACTION_YES, 0))
            .addAction(0, "No", action(ACTION_NO, 1))
            .addAction(0, "Review", action(ACTION_REVIEW, 2))
            .build()
        NotificationManagerCompat.from(ctx).notify(o.id.toInt(), n)
    }

    /** Morning summary: how many classes still need an answer / catching up. */
    @SuppressLint("MissingPermission")
    fun showSummary(ctx: Context, toConfirm: Int, missed: Int, warnings: List<String> = emptyList()) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val open = openApp(ctx, if (toConfirm > 0) "confirm" else "missed", if (toConfirm > 0) 100 else 101)
        val text = listOfNotNull(
            if (toConfirm > 0) "$toConfirm to confirm" else null,
            if (missed > 0) "$missed to catch up" else null
        ).joinToString(" · ").let { base -> if (warnings.isEmpty()) base else base + "\n" + warnings.joinToString("\n") }
        val n = NotificationCompat.Builder(ctx, SUMMARY_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_my_calendar)
            .setContentTitle("Attendance summary")
            .setContentText(text.substringBefore("\n"))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(ctx).notify(999999, n)
    }
}

/** Runs when you tap Yes / No on the notification: saves the answer without opening the app. */
class AttendanceActionReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val id = intent.getLongExtra(Notifier.EXTRA_ID, -1)
        if (id < 0) return
        val status = when (intent.action) {
            Notifier.ACTION_YES -> AttendanceStatus.ATTENDED
            Notifier.ACTION_REVIEW -> AttendanceStatus.REVIEW
            else -> AttendanceStatus.MISSED
        }
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                AppDatabase.get(ctx).dao().setStatus(id, status)
                NotificationManagerCompat.from(ctx).cancel(id.toInt())
                AutoSync.pushNow(ctx)
            } finally {
                NotificationManagerCompat.from(ctx).cancel(id.toInt())
                pending.finish()
            }
        }
    }
}