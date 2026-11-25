package com.keefer.attendance

import android.app.DatePickerDialog
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.keefer.attendance.data.AppDatabase
import com.keefer.attendance.data.AttendanceStatus
import com.keefer.attendance.data.OffPeriod
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

private val OFF_FMT = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.ENGLISH)

/** Reading week, holidays: every class in the range is cancelled (no notification, not counted). */
@Composable
fun DaysOffScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val dao = remember { AppDatabase.get(ctx).dao() }
    val scope = rememberCoroutineScope()
    val periods by remember { dao.offPeriods() }.collectAsState(initial = emptyList())
    var label by remember { mutableStateOf("Reading week") }
    var start by remember { mutableStateOf<LocalDate?>(null) }
    var end by remember { mutableStateOf<LocalDate?>(null) }

    fun pick(initial: LocalDate?, onPicked: (LocalDate) -> Unit) {
        val d = initial ?: LocalDate.now()
        DatePickerDialog(ctx, { _, y, m, day -> onPicked(LocalDate.of(y, m + 1, day)) },
            d.year, d.monthValue - 1, d.dayOfMonth).show()
    }

    fun add(s: LocalDate, e: LocalDate, name: String) {
        scope.launch(Dispatchers.IO) {
            val terms = dao.terms().first()
            val term = terms.firstOrNull { !s.isBefore(it.startDate) && !s.isAfter(it.endDate) }
                ?: terms.firstOrNull() ?: return@launch
            History.record(ctx, "Added days off") {
                // only classes that aren't already cancelled; remember each one's status so Remove can put it back exactly
                val affected = dao.occurrencesInRange(term.id, s, e).filter { it.status != AttendanceStatus.CANCELLED }
                val saved = if (affected.isEmpty()) "-"
                else affected.joinToString(",") { "${it.id}:${it.status.name}:${if (it.caughtUp) 1 else 0}" }
                dao.insertOffPeriod(OffPeriod(termId = term.id, label = name.ifBlank { "Day off" }, startDate = s, endDate = e, cancelled = saved))
                affected.map { it.id }.chunked(500).forEach { dao.cancelIds(it) }
            }
            Scheduler.run(ctx)
        }
    }

    fun remove(p: OffPeriod) {
        scope.launch(Dispatchers.IO) {
            History.record(ctx, "Removed days off") {
                dao.deleteOffPeriod(p.id)
                when {
                    p.cancelled.isBlank() ->   // an older entry with no record: fall back to restoring the whole range
                        dao.restoreRange(p.termId, p.startDate, p.endDate)
                    p.cancelled != "-" -> p.cancelled.split(",").forEach { entry ->
                        val parts = entry.split(":")
                        val o = dao.occurrence(parts[0].toLong())
                        // only classes THIS range cancelled, and only if they're still cancelled
                        if (o != null && o.status == AttendanceStatus.CANCELLED) {
                            dao.update(o.copy(status = AttendanceStatus.valueOf(parts[1]), caughtUp = parts.getOrNull(2) == "1"))
                        }
                    }
                    else -> {}
                }
            }
            Scheduler.run(ctx)
        }
    }

    Column(
        Modifier.fillMaxSize().systemBarsPadding().padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Back") }
            Text("Days off", style = MaterialTheme.typography.titleLarge)
        }
        Text("Classes inside these dates are cancelled: no notification, and they don't count as missed. Single day? Pick the same start and end.")

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Add days off", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    value = label, onValueChange = { label = it }, singleLine = true,
                    label = { Text("Name (e.g. Reading week)") }, modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { pick(start) { d -> start = d; val e = end; if (e == null || e.isBefore(d)) end = d } },
                        modifier = Modifier.weight(1f)
                    ) { Text(start?.format(OFF_FMT) ?: "Start date") }
                    OutlinedButton(onClick = { pick(end ?: start) { d -> end = d } }, modifier = Modifier.weight(1f)) {
                        Text(end?.format(OFF_FMT) ?: "End date")
                    }
                }
                val s = start
                val e = end
                Button(
                    enabled = s != null && e != null && !e.isBefore(s),
                    onClick = { if (s != null && e != null) { add(s, e, label); start = null; end = null } }
                ) { Text("Add days off") }
            }
        }

        if (periods.isNotEmpty()) Text("Your days off", style = MaterialTheme.typography.titleMedium)
        periods.forEach { p ->
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(start = 12.dp, top = 4.dp, bottom = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.label, style = MaterialTheme.typography.titleSmall)
                        val days = ChronoUnit.DAYS.between(p.startDate, p.endDate) + 1
                        Text("${p.startDate.format(OFF_FMT)} – ${p.endDate.format(OFF_FMT)} ($days day${if (days == 1L) "" else "s"})",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { remove(p) }) { Text("Remove") }
                }
            }
        }
    }
}