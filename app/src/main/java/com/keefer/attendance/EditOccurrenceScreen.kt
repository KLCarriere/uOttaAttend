package com.keefer.attendance

import android.app.DatePickerDialog
import android.app.TimePickerDialog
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
import com.keefer.attendance.data.AppDatabase
import com.keefer.attendance.data.AttendanceStatus
import com.keefer.attendance.data.Occurrence
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private val EDIT_FMT = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.ENGLISH)

/** Loads the class, then shows the edit form. */
@Composable
fun EditOccurrenceScreen(id: Long, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var occ by remember { mutableStateOf<Occurrence?>(null) }
    LaunchedEffect(id) { occ = withContext(Dispatchers.IO) { AppDatabase.get(ctx).dao().occurrence(id) } }
    occ?.let { EditForm(it, onBack) }
}

@Composable
private fun EditForm(o: Occurrence, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val dao = remember { AppDatabase.get(ctx).dao() }
    val scope = rememberCoroutineScope()
    val meetingId = o.meetingId                       // null = one-off event
    var future by remember { mutableStateOf(false) }  // true = this and all future classes
    var date by remember { mutableStateOf(o.date) }
    var start by remember { mutableStateOf(o.startTime) }
    var end by remember { mutableStateOf(o.endTime) }
    var room by remember { mutableStateOf(o.room) }
    var name by remember { mutableStateOf(o.title.substringAfter(" - ", o.title)) }   // the part after the course code

    fun pickTime(initial: LocalTime, onPicked: (LocalTime) -> Unit) {
        TimePickerDialog(ctx, { _, h, m -> onPicked(LocalTime.of(h, m)) }, initial.hour, initial.minute, true).show()
    }

    Column(
        Modifier.fillMaxSize().systemBarsPadding().padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Back") }
            Text("Edit class", style = MaterialTheme.typography.titleLarge)
        }
        Text(o.title, style = MaterialTheme.typography.titleMedium)

        if (meetingId != null) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!future, { future = false }, { Text("Only this class") })
                FilterChip(future, { future = true }, { Text("This and all future classes") })
            }
        }

        if (!future) {
            OutlinedButton(onClick = {
                DatePickerDialog(ctx, { _, y, m, d -> date = LocalDate.of(y, m + 1, d) },
                    date.year, date.monthValue - 1, date.dayOfMonth).show()
            }, modifier = Modifier.fillMaxWidth()) { Text("Date: ${date.format(EDIT_FMT)}") }
        } else {
            Text("Changes apply to every ${o.date.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() }} class from ${o.date.format(EDIT_FMT)} on.")
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { pickTime(start) { start = it } }, modifier = Modifier.weight(1f)) { Text("Starts $start") }
            OutlinedButton(onClick = { pickTime(end) { end = it } }, modifier = Modifier.weight(1f)) { Text("Ends $end") }
        }
        if (!end.isAfter(start)) Text("End time must be after the start time.", color = MaterialTheme.colorScheme.error)

        OutlinedTextField(
            value = name, onValueChange = { name = it }, singleLine = true,
            label = { Text("Name (shown after the course code)") }, modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = room, onValueChange = { room = it }, singleLine = true,
            label = { Text("Room") }, modifier = Modifier.fillMaxWidth()
        )

        Button(
            enabled = end.isAfter(start),
            onClick = {
                scope.launch {
                    withContext(Dispatchers.IO) {
                        val now = LocalDateTime.now()
                        val cleaned = name.trim()
                        val newTitle = if (!o.title.contains(" - ")) cleaned.ifBlank { o.title }
                        else o.title.substringBefore(" - ") + " - " + cleaned.ifBlank { o.title.substringAfter(" - ") }
                        val newStatus = when (o.status) {
                            AttendanceStatus.UPCOMING, AttendanceStatus.UNCONFIRMED ->
                                if (LocalDateTime.of(date, end).isBefore(now)) AttendanceStatus.UNCONFIRMED else AttendanceStatus.UPCOMING
                            else -> o.status
                        }
                        History.record(ctx, "Edited class") {
                            dao.update(o.copy(title = newTitle, date = date, startTime = start, endTime = end, room = room.trim(), status = newStatus))
                            if (future && meetingId != null) {
                                dao.updateFuture(meetingId, o.date, start, end, room.trim(), newTitle)
                                dao.updateMeeting(meetingId, start, end, room.trim())
                            }
                        }
                        Scheduler.run(ctx)   // re-sets the next alarm in case a time changed
                    }
                    onBack()
                }
            }
        ) { Text("Save") }
    }
}