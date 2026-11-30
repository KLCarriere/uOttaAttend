package com.keefer.attendance

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.keefer.attendance.data.AppDatabase
import com.keefer.attendance.data.AttendanceStatus
import com.keefer.attendance.data.Component
import com.keefer.attendance.data.Occurrence
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * Two alarms at a time:
 *  1. the NEXT class to end (+ your delay setting) -> "Did you attend?"
 *  2. the daily morning summary.
 */
object Scheduler {

    suspend fun run(ctx: Context) {
        val dao = AppDatabase.get(ctx).dao()
        val delay = Prefs.delayMinutes(ctx).toLong()
        val now = LocalDateTime.now()
        val cutoff = now.minusMinutes(delay)          // classes that ended at least `delay` minutes ago
        for (o in dao.dueUpcoming(cutoff.toLocalDate(), cutoff.toLocalTime())) {
            dao.setStatus(o.id, AttendanceStatus.UNCONFIRMED)
            // only ping for recent classes (not after days with the phone off)
            if (LocalDateTime.of(o.date, o.endTime).plusMinutes(delay).isAfter(now.minusHours(6))) Notifier.show(ctx, o)
        }
        scheduleNextClass(ctx, dao.nextUpcoming(), delay)
        scheduleSummary(ctx)
    }

    private fun pending(ctx: Context, code: Int, cls: Class<*>) = PendingIntent.getBroadcast(
        ctx, code, Intent(ctx, cls), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun setAlarm(ctx: Context, at: LocalDateTime, pi: PendingIntent) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val ms = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms())
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi)
        else
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi)   // fallback: may be a bit late
    }

    private fun scheduleNextClass(ctx: Context, next: Occurrence?, delay: Long) {
        val pi = pending(ctx, 1, ClassEndReceiver::class.java)
        if (next == null) { ctx.getSystemService(AlarmManager::class.java).cancel(pi); return }
        setAlarm(ctx, LocalDateTime.of(next.date, next.endTime).plusMinutes(delay), pi)
    }

    /** Cancels both alarms (used by the full app reset). */
    fun cancelAll(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        am.cancel(pending(ctx, 1, ClassEndReceiver::class.java))
        am.cancel(pending(ctx, 2, SummaryReceiver::class.java))
    }

    fun scheduleSummary(ctx: Context) {
        var t = LocalDateTime.of(LocalDate.now(), Prefs.summaryTime(ctx))
        if (!t.isAfter(LocalDateTime.now())) t = t.plusDays(1)
        setAlarm(ctx, t, pending(ctx, 2, SummaryReceiver::class.java))
    }

    /** Morning summary: only sends something if there's something to do. */
    suspend fun sendSummary(ctx: Context) {
        val dao = AppDatabase.get(ctx).dao()
        val toConfirm = dao.unconfirmedCount()
        val missed = dao.missedCount()
        if (toConfirm + missed > 0) Notifier.showSummary(ctx, toConfirm, missed, limitWarnings(dao))
        scheduleSummary(ctx)
    }

    /** Temporary test: adds a fake class (an hour long) that ends in ~1 minute. */
    suspend fun scheduleTest(ctx: Context) {
        val dao = AppDatabase.get(ctx).dao()
        val c = dao.firstCourse() ?: return
        dao.deleteTestRows()
        val end = LocalDateTime.now().plusMinutes(1).withSecond(0).withNano(0)
        dao.insertOccurrences(listOf(Occurrence(
            courseId = c.id, component = Component.LECTURE, title = "TEST CLASS",
            date = end.toLocalDate(),
            startTime = if (end.toLocalTime().isAfter(LocalTime.of(1, 0))) end.toLocalTime().minusMinutes(60) else LocalTime.MIDNIGHT,
            endTime = end.toLocalTime()
        )))
        run(ctx)
    }
}

/** Fires when a class ends (+delay), and again after the phone reboots (alarms are lost on reboot). */
class ClassEndReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch { try { Scheduler.run(ctx); AutoSync.pushNow(ctx) } finally { pending.finish() } }
    }
}

/** Fires at your chosen morning time. */
class SummaryReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch { try { Scheduler.sendSummary(ctx) } finally { pending.finish() } }
    }
}