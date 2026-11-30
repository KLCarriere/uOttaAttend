package com.keefer.attendance

import android.app.AlarmManager
import android.app.TimePickerDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.keefer.attendance.data.AppDatabase
import java.time.LocalTime

@Composable
fun SettingsScreen(onBack: () -> Unit, onImport: () -> Unit, onDaysOff: () -> Unit, onCourses: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var delay by remember { mutableStateOf(Prefs.delayMinutes(ctx)) }
    var summary by remember { mutableStateOf(Prefs.summaryTime(ctx)) }
    var refresh by remember { mutableStateOf(0) }
    var resetStep by remember { mutableStateOf(0) }
    var theme by remember { mutableStateOf(Prefs.themeFlow(ctx).value) }
    var weekStart by remember { mutableStateOf(Prefs.weekStart(ctx)) }
    var hoursMode by remember { mutableStateOf(Prefs.hoursMode(ctx)) }

    // re-check permission status when you come back from the system settings pages
    DisposableEffect(Unit) {
        val lc = (ctx as ComponentActivity).lifecycle
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) refresh++ }
        lc.addObserver(obs)
        onDispose { lc.removeObserver(obs) }
    }
    val am = ctx.getSystemService(AlarmManager::class.java)
    val exactOk = refresh >= 0 && (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms())
    val batteryOk = refresh >= 0 &&
            ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
    fun reschedule() { scope.launch(Dispatchers.IO) { Scheduler.run(ctx) } }
    fun performReset() {
        scope.launch {
            withContext(Dispatchers.IO) {
                AppDatabase.get(ctx).clearAllTables()
                Scheduler.cancelAll(ctx)
                NotificationManagerCompat.from(ctx).cancelAll()
                Prefs.clear(ctx)
                History.clear()   // nothing to undo after a reset
            }
            onBack()
        }
    }
    fun openSystem(action: String) =
        ctx.startActivity(Intent(action, Uri.parse("package:${ctx.packageName}")))

    Column(
        Modifier.fillMaxSize().systemBarsPadding().padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Back") }
            Text("Settings", style = MaterialTheme.typography.titleLarge)
        }

        Text("Appearance", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0 to "Dark", 1 to "Light", 2 to "Follow phone").forEach { (v, label) ->
                FilterChip(theme == v, { theme = v; Prefs.setTheme(ctx, v) }, { Text(label) })
            }
        }

        Text("Week starts on", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(java.time.DayOfWeek.SUNDAY to "Sunday", java.time.DayOfWeek.MONDAY to "Monday", java.time.DayOfWeek.SATURDAY to "Saturday").forEach { (d, label) ->
                FilterChip(weekStart == d, { weekStart = d; Prefs.setWeekStart(ctx, d) }, { Text(label) })
            }
        }

        Text("Calendar hours", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0 to "8 am – 9 pm", 1 to "Fit my classes", 2 to "All 24 hours").forEach { (v, label) ->
                FilterChip(hoursMode == v, { hoursMode = v; Prefs.setHoursMode(ctx, v) }, { Text(label) })
            }
        }
        Text("8 am – 9 pm grows if a class falls outside it. \"Fit my classes\" runs from your earliest class start to your latest class end.", style = MaterialTheme.typography.bodySmall)

        Text("Attendance notification", style = MaterialTheme.typography.titleMedium)
        Text("Ask me after class ends:")
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0, 5, 10, 15, 30).forEach { m ->
                FilterChip(delay == m, {
                    delay = m; Prefs.setDelayMinutes(ctx, m); reschedule()
                }, { Text(if (m == 0) "Right away" else "$m min") })
            }
        }

        Text("Morning summary", style = MaterialTheme.typography.titleMedium)
        Text("A daily reminder about classes you haven't answered and missed classes to catch up on.")
        OutlinedButton(onClick = {
            TimePickerDialog(ctx, { _, h, m ->
                val t = LocalTime.of(h, m)
                summary = t; Prefs.setSummaryTime(ctx, t); reschedule()
            }, summary.hour, summary.minute, true).show()
        }) { Text("Time: $summary") }

        Text("Reliable notifications", style = MaterialTheme.typography.titleMedium)
        Text(if (exactOk) "✓ Exact alarms allowed" else "✗ Exact alarms not allowed (notifications may be late)")
        if (!exactOk && Build.VERSION.SDK_INT >= 31) {
            OutlinedButton(onClick = { openSystem(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM) }) { Text("Allow exact alarms") }
        }
        Text(if (batteryOk) "✓ Battery: unrestricted" else "✗ Battery: Samsung may delay or block notifications")
        if (!batteryOk) {
            OutlinedButton(onClick = { openSystem(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS) }) { Text("Allow unrestricted battery") }
        }
        Text(
            "On Samsung, also check: Settings → Battery → Background usage limits → Never sleeping apps → add Attendance.",
            style = MaterialTheme.typography.bodySmall
        )

        Text("Tools", style = MaterialTheme.typography.titleMedium)
        Button(onClick = onCourses) { Text("Courses & miss limits") }
        Button(onClick = onDaysOff) { Text("Days off (reading week, holidays)") }
        Button(onClick = onImport) { Text("Import schedule PDF") }
        BackupSection()
        SyncSection()
        OutlinedButton(onClick = { scope.launch(Dispatchers.IO) { Scheduler.scheduleTest(ctx) } }) {
            Text("Test: class ending in 1 min")
        }
        OutlinedButton(onClick = { scope.launch(Dispatchers.IO) { Scheduler.sendSummary(ctx) } }) {
            Text("Test: send summary now")
        }

        Text("Danger zone", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
        OutlinedButton(onClick = { resetStep = 1 }) {
            Text("Reset app…", color = MaterialTheme.colorScheme.error)
        }
    }

    ResetDialogs(resetStep, { resetStep = it }, { resetStep = 0; performReset() })
}