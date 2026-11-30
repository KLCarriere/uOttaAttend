package com.keefer.attendance

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.keefer.attendance.data.Component
import com.keefer.attendance.data.ParsedMeeting
import com.keefer.attendance.data.ParsedSchedule
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

private val DATE_FMT = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.ENGLISH)
private fun typeName(c: Component) = when (c) {
    Component.LECTURE -> "Lecture"; Component.LABORATORY -> "Lab"; Component.TUTORIAL -> "Tutorial"; Component.OTHER -> "Other"
}
private fun dayName(d: DayOfWeek) = d.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)

/**
 * Pick a photo or screenshot of a timetable. The text is read on the phone, turned into a GUESS at the weekly classes,
 * and shown here so you can fix, add or delete anything before it goes any further.
 */
@Composable
fun PhotoImportScreen(onBack: () -> Unit, onDone: (ParsedSchedule) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var raw by remember { mutableStateOf("") }
    var debug by remember { mutableStateOf("") }          // every line with its position, for tuning the reader
    var started by remember { mutableStateOf(false) }
    var termName by remember { mutableStateOf("") }
    var termStart by remember { mutableStateOf<LocalDate?>(null) }
    var termEnd by remember { mutableStateOf<LocalDate?>(null) }
    val meetings = remember { mutableStateListOf<DraftMeeting>() }
    var editing by remember { mutableStateOf<Int?>(null) }      // index being edited; -1 = a new class

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true; message = null
        scope.launch {
            try {
                val lines = PhotoOcr.read(ctx, uri)
                raw = lines.sortedWith(compareBy({ it.top }, { it.left })).joinToString("\n") { it.text }
                debug = lines.joinToString("\n") { "${it.left},${it.top},${it.right},${it.bottom}\t${it.text}" }
                val draft = PhotoParser.parse(lines)
                termName = draft.termName; termStart = draft.start; termEnd = draft.end
                meetings.clear(); meetings.addAll(draft.meetings)
                started = true
                message = if (draft.meetings.isEmpty()) "I couldn't pick out any classes (${lines.size} lines of text read). You can add them by hand below."
                else "Found ${draft.meetings.size} weekly class${if (draft.meetings.size == 1) "" else "es"} (${draft.layout} layout). Check every one: photos are easy to misread."
            } catch (e: Exception) {
                message = "Couldn't read that picture: ${e.message}"
            }
            busy = false
        }
    }

    fun pickDate(initial: LocalDate?, onPicked: (LocalDate) -> Unit) {
        val d = initial ?: LocalDate.now()
        DatePickerDialog(ctx, { _, y, m, day -> onPicked(LocalDate.of(y, m + 1, day)) }, d.year, d.monthValue - 1, d.dayOfMonth).show()
    }

    val ts = termStart; val te = termEnd
    val ready = started && meetings.isNotEmpty() && meetings.all { it.code.isNotBlank() && it.end.isAfter(it.start) } &&
            ts != null && te != null && !te.isBefore(ts)

    Column(Modifier.fillMaxSize().systemBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Back") }
            Text("Import from a photo", style = MaterialTheme.typography.titleLarge)
        }
        Text("Choose a photo or screenshot of your timetable (a list or a weekly grid). The text is read on your phone; nothing is uploaded.",
            style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { picker.launch(arrayOf("image/*")) }, enabled = !busy) { Text(if (busy) "Reading…" else "Choose picture") }
            if (!started) OutlinedButton(onClick = {
                val t = PhotoParser.parse(emptyList()); termName = t.termName; termStart = t.start; termEnd = t.end; started = true
            }) { Text("Enter by hand") }
        }
        message?.let { Text(it) }

        if (started) {
            OutlinedTextField(termName, { termName = it }, singleLine = true, label = { Text("Semester name") }, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { pickDate(termStart) { termStart = it; val e = termEnd; if (e == null || e.isBefore(it)) termEnd = it } }, modifier = Modifier.weight(1f)) {
                    Text("Starts ${termStart?.format(DATE_FMT) ?: "?"}")
                }
                OutlinedButton(onClick = { pickDate(termEnd ?: termStart) { termEnd = it } }, modifier = Modifier.weight(1f)) {
                    Text("Ends ${termEnd?.format(DATE_FMT) ?: "?"}")
                }
            }
            Text("Classes repeat weekly between these dates. Reading week etc. can be added afterwards under Days off.", style = MaterialTheme.typography.bodySmall)

            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(meetings) { i, m ->
                    Card(Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(start = 12.dp, top = 4.dp, bottom = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(if (m.code.isBlank()) "⚠ Needs a course code" else "${m.code}  ${m.title}".trim(), style = MaterialTheme.typography.titleSmall)
                                Text("${m.section} ${typeName(m.component)} · ${dayName(m.day)} ${m.start}–${m.end}" + if (m.room.isNotBlank()) " · ${m.room}" else "",
                                    style = MaterialTheme.typography.bodySmall)
                                if (m.guessed) Text("⚠ Times estimated from the picture: please check", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                if (m.component == Component.OTHER) Text("Type not found: set Lecture / Lab / Tutorial", style = MaterialTheme.typography.bodySmall)
                            }
                            TextButton(onClick = { editing = i }) { Text("Edit") }
                            TextButton(onClick = { meetings.removeAt(i) }) { Text("Delete") }
                        }
                    }
                }
                item { OutlinedButton(onClick = { editing = -1 }) { Text("+ Add a class") } }
            }
            if (raw.isNotEmpty()) Row {
                TextButton(onClick = { clipboard.setText(AnnotatedString(raw)) }) { Text("Copy text") }
                TextButton(onClick = { clipboard.setText(AnnotatedString(debug)) }) { Text("Copy text + positions") }
            }
            Button(enabled = ready, onClick = {
                onDone(ParsedSchedule(termName.trim().ifBlank { "Imported" }, ts!!, te!!, meetings.map {
                    ParsedMeeting(it.code.trim(), it.title.trim().ifBlank { it.code.trim() }, it.section.trim(), it.component, it.day, it.start, it.end, it.room.trim())
                }))
            }) { Text("Use these classes") }
        }
    }

    editing?.let { idx ->
        EditMeetingDialog(
            initial = meetings.getOrNull(idx) ?: DraftMeeting("", "", "", Component.LECTURE, DayOfWeek.MONDAY, LocalTime.of(8, 30), LocalTime.of(9, 50), ""),
            onDismiss = { editing = null },
            onSave = { m -> if (idx >= 0 && idx < meetings.size) meetings[idx] = m else meetings.add(m); editing = null }
        )
    }
}

@Composable
private fun EditMeetingDialog(initial: DraftMeeting, onDismiss: () -> Unit, onSave: (DraftMeeting) -> Unit) {
    val ctx = LocalContext.current
    var code by remember { mutableStateOf(initial.code) }
    var title by remember { mutableStateOf(initial.title) }
    var section by remember { mutableStateOf(initial.section) }
    var comp by remember { mutableStateOf(initial.component) }
    var day by remember { mutableStateOf(initial.day) }
    var start by remember { mutableStateOf(initial.start) }
    var end by remember { mutableStateOf(initial.end) }
    var room by remember { mutableStateOf(initial.room) }

    fun pickTime(t: LocalTime, onPicked: (LocalTime) -> Unit) {
        TimePickerDialog(ctx, { _, h, m -> onPicked(LocalTime.of(h, m)) }, t.hour, t.minute, true).show()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Class") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(code, { code = it.uppercase() }, singleLine = true, label = { Text("Course code (e.g. ELG 3136)") })
                OutlinedTextField(title, { title = it }, singleLine = true, label = { Text("Course name") })
                OutlinedTextField(section, { section = it.uppercase() }, singleLine = true, label = { Text("Section (e.g. A00)") })
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Component.values().forEach { c -> FilterChip(comp == c, { comp = c }, { Text(typeName(c)) }) }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DayOfWeek.values().forEach { d -> FilterChip(day == d, { day = d }, { Text(dayName(d)) }) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { pickTime(start) { start = it } }, modifier = Modifier.weight(1f)) { Text("Starts $start") }
                    OutlinedButton(onClick = { pickTime(end) { end = it } }, modifier = Modifier.weight(1f)) { Text("Ends $end") }
                }
                if (!end.isAfter(start)) Text("End must be after start.", color = MaterialTheme.colorScheme.error)
                OutlinedTextField(room, { room = it }, singleLine = true, label = { Text("Room") })
            }
        },
        confirmButton = {
            TextButton(enabled = code.isNotBlank() && end.isAfter(start), onClick = {
                onSave(DraftMeeting(code.trim(), title.trim(), section.trim(), comp, day, start, end, room.trim()))
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}