package com.keefer.attendance

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.keefer.attendance.data.AppDatabase
import com.keefer.attendance.data.AttendanceStatus
import com.keefer.attendance.data.Component
import com.keefer.attendance.data.EventKind
import com.keefer.attendance.data.Meeting
import com.keefer.attendance.data.Occurrence
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

private val ADD_FMT = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.ENGLISH)

private class Type(val label: String, val kind: EventKind, val component: Component, val isClass: Boolean)

private val TYPES = listOf(
    Type("Lecture", EventKind.CLASS, Component.LECTURE, true),
    Type("Lab", EventKind.CLASS, Component.LABORATORY, true),
    Type("Tutorial", EventKind.CLASS, Component.TUTORIAL, true),
    Type("Midterm", EventKind.MIDTERM, Component.OTHER, false),
    Type("Quiz", EventKind.QUIZ, Component.OTHER, false),
    Type("Extra lab", EventKind.EXTRA_LAB, Component.LABORATORY, false),
    Type("Other", EventKind.OTHER, Component.OTHER, false)
)

/** Add any kind of timeslot: a lecture, lab or tutorial (one-off or repeating weekly), or a midterm, quiz, etc. */
@Composable
fun AddEventScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val dao = remember { AppDatabase.get(ctx).dao() }
    val scope = rememberCoroutineScope()
    val courses by remember { dao.allCourses() }.collectAsState(initial = emptyList())
    val terms by remember { dao.terms() }.collectAsState(initial = emptyList())
    var courseId by remember { mutableStateOf<Long?>(null) }
    var type by remember { mutableStateOf(TYPES[0]) }
    var name by remember { mutableStateOf(TYPES[0].label) }
    var section by remember { mutableStateOf("") }
    var date by remember { mutableStateOf(LocalDate.now()) }
    var start by remember { mutableStateOf(LocalTime.of(9, 0)) }
    var end by remember { mutableStateOf(LocalTime.of(10, 0)) }
    var room by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf(false) }
    var untilPicked by remember { mutableStateOf<LocalDate?>(null) }
    var everyText by remember { mutableStateOf("1") }
    var unit by remember { mutableStateOf(ChronoUnit.WEEKS) }
    var endByCount by remember { mutableStateOf(false) }
    var countText by remember { mutableStateOf("10") }

    val course = courses.firstOrNull { it.id == (courseId ?: courses.firstOrNull()?.id) }
    val intraday = unit == ChronoUnit.MINUTES || unit == ChronoUnit.HOURS
    val until = untilPicked ?: if (intraday) date
    else (terms.firstOrNull { it.id == course?.termId }?.endDate ?: date.plusWeeks(12))
    val every = everyText.toIntOrNull()?.takeIf { it >= 1 } ?: 0
    val count = countText.toIntOrNull()?.coerceIn(1, 500) ?: 0
    val repeating = repeat
    val validRepeat = !repeat || (every >= 1 && (if (endByCount) count >= 1 else !until.isBefore(date)))

    fun pickTime(initial: LocalTime, onPicked: (LocalTime) -> Unit) {
        TimePickerDialog(ctx, { _, h, m -> onPicked(LocalTime.of(h, m)) }, initial.hour, initial.minute, true).show()
    }
    fun pickDate(initial: LocalDate, onPicked: (LocalDate) -> Unit) {
        DatePickerDialog(ctx, { _, y, m, d -> onPicked(LocalDate.of(y, m + 1, d)) },
            initial.year, initial.monthValue - 1, initial.dayOfMonth).show()
    }

    Column(
        Modifier.fillMaxSize().systemBarsPadding().padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Back") }
            Text("Add to calendar", style = MaterialTheme.typography.titleLarge)
        }

        Text("Course", style = MaterialTheme.typography.titleSmall)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            courses.forEach { c -> FilterChip(course?.id == c.id, { courseId = c.id; untilPicked = null }, { Text(c.code) }) }
        }

        Text("Type", style = MaterialTheme.typography.titleSmall)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TYPES.forEach { t -> FilterChip(type == t, { type = t; name = t.label }, { Text(t.label) }) }
        }

        OutlinedTextField(
            value = name, onValueChange = { name = it }, singleLine = true,
            label = { Text("Name") }, modifier = Modifier.fillMaxWidth()
        )
        if (type.isClass) {
            OutlinedTextField(
                value = section, onValueChange = { section = it }, singleLine = true,
                label = { Text("Section (optional, e.g. A00)") }, modifier = Modifier.fillMaxWidth()
            )
        }

        OutlinedButton(onClick = { pickDate(date) { date = it } }, modifier = Modifier.fillMaxWidth()) {
            Text("Date: ${date.format(ADD_FMT)}")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { pickTime(start) { start = it } }, modifier = Modifier.weight(1f)) { Text("Starts $start") }
            OutlinedButton(onClick = { pickTime(end) { end = it } }, modifier = Modifier.weight(1f)) { Text("Ends $end") }
        }
        if (!end.isAfter(start)) Text("End time must be after the start time.", color = MaterialTheme.colorScheme.error)

        OutlinedTextField(
            value = room, onValueChange = { room = it }, singleLine = true,
            label = { Text("Room (optional)") }, modifier = Modifier.fillMaxWidth()
        )

        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = repeat, onCheckedChange = { repeat = it })
            Text("  Repeat")
        }
        if (repeat) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Every")
                OutlinedTextField(
                    value = everyText, onValueChange = { everyText = it.filter(Char::isDigit).take(3) },
                    singleLine = true, modifier = Modifier.width(88.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                )
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    ChronoUnit.MINUTES to "minutes", ChronoUnit.HOURS to "hours", ChronoUnit.DAYS to "days",
                    ChronoUnit.WEEKS to "weeks", ChronoUnit.MONTHS to "months"
                ).forEach { (u, label) -> FilterChip(unit == u, { unit = u; untilPicked = null }, { Text(label) }) }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!endByCount, { endByCount = false }, { Text("Until a date") })
                FilterChip(endByCount, { endByCount = true }, { Text("After a number of times") })
            }
            if (endByCount) {
                OutlinedTextField(
                    value = countText, onValueChange = { countText = it.filter(Char::isDigit).take(3) },
                    singleLine = true, label = { Text("Number of times (max 500)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth()
                )
            } else {
                OutlinedButton(onClick = { pickDate(until) { untilPicked = it } }, modifier = Modifier.fillMaxWidth()) {
                    Text("Until: ${until.format(ADD_FMT)}")
                }
                if (until.isBefore(date)) Text("The last date must be on or after the first date.", color = MaterialTheme.colorScheme.error)
            }
            Text(
                "Repeats every ${if (every == 1) "" else "$every "}${unit.name.lowercase().let { if (every == 1) it.dropLast(1) else it }}" +
                        (if (intraday) ". Repeats that would run past midnight are skipped." else "") +
                        " At most 500 are created.",
                style = MaterialTheme.typography.bodySmall
            )
        }

        Button(
            enabled = course != null && end.isAfter(start) && validRepeat,
            onClick = {
                course?.let { c ->
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            val now = LocalDateTime.now()
                            val title = "${c.code} - " + listOf(section.trim(), name.trim().ifBlank { type.label })
                                .filter { it.isNotBlank() }.joinToString(" ")
                            fun status(d: LocalDate, e: LocalTime) =
                                if (LocalDateTime.of(d, e).isBefore(now)) AttendanceStatus.UNCONFIRMED else AttendanceStatus.UPCOMING

                            History.record(ctx, "Added ${type.label.lowercase()}") {
                                if (repeating) {
                                    val dur = Duration.between(start, end)
                                    val base = LocalDateTime.of(date, start)
                                    val starts = mutableListOf<LocalDateTime>()
                                    var k = 0
                                    while (starts.size < 500 && k < 5000) {
                                        val s = base.plus(k.toLong() * every, unit)
                                        if (if (endByCount) k >= count else s.toLocalDate().isAfter(until)) break
                                        if (s.plus(dur).toLocalDate() == s.toLocalDate()) starts += s   // skip any that run past midnight
                                        k++
                                    }
                                    // days / weeks / months series are linked, so "edit this and future" works; minute/hour repeats are separate classes
                                    val linked = unit != ChronoUnit.MINUTES && unit != ChronoUnit.HOURS && starts.isNotEmpty()
                                    val meetingId = if (linked) dao.insertMeeting(Meeting(
                                        courseId = c.id, component = type.component, section = section.trim(),
                                        dayOfWeek = date.dayOfWeek, startTime = start, endTime = end, room = room.trim(),
                                        instructor = "", startDate = starts.first().toLocalDate(), endDate = starts.last().toLocalDate()
                                    )) else null
                                    dao.insertOccurrences(starts.map { s ->
                                        val e = s.plus(dur).toLocalTime()
                                        Occurrence(
                                            courseId = c.id, meetingId = meetingId, kind = type.kind, component = type.component,
                                            title = title, date = s.toLocalDate(), startTime = s.toLocalTime(), endTime = e,
                                            room = room.trim(), status = status(s.toLocalDate(), e)
                                        )
                                    })
                                } else {
                                    dao.insertOccurrences(listOf(Occurrence(
                                        courseId = c.id, meetingId = null, kind = type.kind, component = type.component,
                                        title = title, date = date, startTime = start, endTime = end, room = room.trim(),
                                        status = status(date, end)
                                    )))
                                }
                            }
                            Scheduler.run(ctx)
                        }
                        onBack()
                    }
                }
            }
        ) { Text(if (repeating) "Add repeating series" else "Add to calendar") }
    }
}