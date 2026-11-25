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

    /** Time of the daily summary for unanswered / missed classes. */
    fun summaryTime(ctx: Context): LocalTime = LocalTime.of(sp(ctx).getInt("sumH", 8), sp(ctx).getInt("sumM", 0))
    fun setSummaryTime(ctx: Context, t: LocalTime) =
        sp(ctx).edit().putInt("sumH", t.hour).putInt("sumM", t.minute).apply()
}