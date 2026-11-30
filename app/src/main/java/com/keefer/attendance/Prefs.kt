package com.keefer.attendance

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.time.LocalTime

/** Small settings store (survives app restarts). */
object Prefs {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Minutes after class end before "Did you attend?" appears. */
    fun delayMinutes(ctx: Context) = sp(ctx).getInt("delay", 0)
    fun setDelayMinutes(ctx: Context, v: Int) = sp(ctx).edit().putInt("delay", v).apply()

    private val theme = MutableStateFlow(-1)

    /** App theme: 0 = dark (default), 1 = light, 2 = follow the phone. A flow, so the whole app updates the moment it changes. */
    fun themeFlow(ctx: Context): StateFlow<Int> {
        if (theme.value < 0) theme.value = sp(ctx).getInt("theme", 0)
        return theme
    }
    fun setTheme(ctx: Context, v: Int) { sp(ctx).edit().putInt("theme", v).apply(); theme.value = v }

    /** Wipes every setting (used by the full app reset). */
    fun clear(ctx: Context) { sp(ctx).edit().clear().apply(); theme.value = 0 }

    /** Calendar zoom: multiplies the hour height so blocks get taller (width is fixed by the 7 columns). */
    fun zoom(ctx: Context) = sp(ctx).getFloat("zoom", 1.2f)
    fun setZoom(ctx: Context, z: Float) = sp(ctx).edit().putFloat("zoom", z).apply()

    /** Font size of the text inside calendar blocks (1.0 = normal, smaller fits more). */
    fun textScale(ctx: Context) = sp(ctx).getFloat("textScale", 1.0f)
    fun setTextScale(ctx: Context, v: Float) = sp(ctx).edit().putFloat("textScale", v).apply()

    /** First day of the calendar week (stored as DayOfWeek 1 = Monday ... 7 = Sunday). Default Sunday. */
    fun weekStart(ctx: Context): java.time.DayOfWeek = java.time.DayOfWeek.of(sp(ctx).getInt("weekStart", 7))
    fun setWeekStart(ctx: Context, d: java.time.DayOfWeek) = sp(ctx).edit().putInt("weekStart", d.value).apply()

    /** Which hours the calendar grid shows: 0 = standard (8 am-9 pm, grows if needed), 1 = fit my classes, 2 = all 24 hours. */
    fun hoursMode(ctx: Context) = sp(ctx).getInt("hoursMode", 0)
    fun setHoursMode(ctx: Context, v: Int) = sp(ctx).edit().putInt("hoursMode", v).apply()

    /** Web sync: server address, the secret sync token, and when it last worked. Never part of backups. */
    fun syncUrl(ctx: Context) = sp(ctx).getString("syncUrl", "https://attendance.kcarriere.cc") ?: ""
    fun setSyncUrl(ctx: Context, v: String) = sp(ctx).edit().putString("syncUrl", v).apply()
    private fun secrets(ctx: Context) = ctx.getSharedPreferences("sync_secret", Context.MODE_PRIVATE)
    fun syncToken(ctx: Context): String {
        val own = secrets(ctx).getString("syncToken", "") ?: ""
        if (own.isNotEmpty()) return own
        // one-time move of a token saved by an older version
        val old = sp(ctx).getString("syncToken", "") ?: ""
        if (old.isNotEmpty()) {
            secrets(ctx).edit().putString("syncToken", old).apply()
            sp(ctx).edit().remove("syncToken").apply()
        }
        return old
    }
    fun setSyncToken(ctx: Context, v: String) {
        secrets(ctx).edit().putString("syncToken", v).apply()
        sp(ctx).edit().remove("syncToken").apply()
    }
    /** Upload automatically after changes and when the app opens (needs a token). On by default. */
    fun autoSync(ctx: Context) = sp(ctx).getBoolean("autoSync", true)
    fun setAutoSync(ctx: Context, v: Boolean) = sp(ctx).edit().putBoolean("autoSync", v).apply()
    /** Why the most recent upload failed ("" = it worked). */
    fun syncError(ctx: Context) = sp(ctx).getString("syncError", "") ?: ""
    fun setSyncError(ctx: Context, v: String) = sp(ctx).edit().putString("syncError", v).apply()
    /** Highest website edit already applied on this phone (so none is applied twice). */
    fun appliedSeq(ctx: Context) = sp(ctx).getLong("appliedSeq", 0L)
    fun setAppliedSeq(ctx: Context, v: Long) = sp(ctx).edit().putLong("appliedSeq", v).apply()
    /** Temporary ids used by website edits -> the real ids the phone gave those new rows (JSON object). */
    fun idMap(ctx: Context) = sp(ctx).getString("idMap", "{}") ?: "{}"
    fun setIdMap(ctx: Context, v: String) = sp(ctx).edit().putString("idMap", v).apply()
    fun lastSync(ctx: Context) = sp(ctx).getString("lastSync", "") ?: ""
    fun setLastSync(ctx: Context, v: String) = sp(ctx).edit().putString("lastSync", v).apply()

    /** Time of the daily summary for unanswered / missed classes. */
    fun summaryTime(ctx: Context): LocalTime = LocalTime.of(sp(ctx).getInt("sumH", 8), sp(ctx).getInt("sumM", 0))
    fun setSummaryTime(ctx: Context, t: LocalTime) =
        sp(ctx).edit().putInt("sumH", t.hour).putInt("sumM", t.minute).apply()
}