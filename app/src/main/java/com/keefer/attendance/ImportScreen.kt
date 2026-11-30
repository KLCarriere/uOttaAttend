package com.keefer.attendance

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.keefer.attendance.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.format.TextStyle
import java.util.Locale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString

@Composable
fun ImportScreen(onBack: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var parsed by remember { mutableStateOf<ParsedSchedule?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var raw by remember { mutableStateOf("") }
    var duplicateOf by remember { mutableStateOf<Term?>(null) }   // an existing semester with the same name
    var photo by remember { mutableStateOf(false) }               // showing the "import from a photo" screen
    var pastAttended by remember { mutableStateOf(false) }       // classes before today start as Attended instead of "to confirm"
    val clipboard = LocalClipboardManager.current

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        message = null
        scope.launch {
            try {
                val text = withContext(Dispatchers.IO) { extractPdfText(ctx, uri) }
                raw = text
                parsed = ScheduleParser.parse(text)
                if (parsed == null) message = "Couldn't find any classes in that PDF."
            } catch (e: Exception) {
                message = "Error reading PDF: ${e.message}"
            }
            busy = false
        }
    }

    /** Saves the schedule. `replace` = an existing semester to delete first (so there's never a duplicate). */
    fun save(p: ParsedSchedule, replace: Term?) {
        scope.launch {
            val dao = AppDatabase.get(ctx).dao()
            withContext(Dispatchers.IO) {
                History.record(ctx, if (replace != null) "Replaced schedule" else "Imported schedule") {
                    if (replace != null) dao.deleteTerm(replace.id)   // its classes, days off etc. go with it
                    importSchedule(dao, p, pastStatus = if (pastAttended) AttendanceStatus.ATTENDED else AttendanceStatus.UNCONFIRMED)
                }
                Scheduler.run(ctx)
            }
            message = "Saved! ${p.termName} classes are in the database."
            parsed = null
        }
    }

    if (photo) {
        PhotoImportScreen(onBack = { photo = false }, onDone = { parsed = it; message = null; photo = false })
        return
    }

    Column(
        Modifier.fillMaxSize().systemBarsPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Import schedule", style = MaterialTheme.typography.headlineMedium)
        TextButton(onClick = onBack) { Text("‹ Back") }

        Button(onClick = { picker.launch(arrayOf("application/pdf")) }, enabled = !busy) {
            Text(if (busy) "Reading…" else "Choose schedule PDF")
        }

        OutlinedButton(onClick = { photo = true }, enabled = !busy) { Text("Import from a photo or screenshot") }

        message?.let { Text(it) }
        if (raw.isNotEmpty()) OutlinedButton(onClick = { clipboard.setText(AnnotatedString(raw)) }) { Text("Copy extracted text") }

        val p = parsed
        if (p != null) {
            Text("${p.termName}: ${p.termStart} to ${p.termEnd} (${p.meetings.size} weekly meetings)")

            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                p.meetings.groupBy { it.courseCode to it.courseTitle }.forEach { (course, list) ->
                    item { Text("${course.first}  ${course.second}", style = MaterialTheme.typography.titleMedium) }
                    items(list) { m ->
                        val day = m.day.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
                        Text("${m.section} ${m.component.name.lowercase()} · $day ${m.start}–${m.end}" +
                                if (m.room.isNotBlank()) " · ${m.room}" else "")
                    }
                }
            }

            Text("Classes that already happened:", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!pastAttended, { pastAttended = false }, { Text("Ask me (To confirm)") })
                FilterChip(pastAttended, { pastAttended = true }, { Text("Mark as attended") })
            }
            Button(onClick = {
                scope.launch {
                    val dao = AppDatabase.get(ctx).dao()
                    val existing = withContext(Dispatchers.IO) { dao.terms().first().firstOrNull { it.name == p.termName } }
                    if (existing != null) duplicateOf = existing else save(p, null)
                }
            }) { Text("Looks right: save") }
        }
    }

    val p = parsed
    duplicateOf?.let { old ->
        AlertDialog(
            onDismissRequest = { duplicateOf = null },
            title = { Text("${old.name} is already imported") },
            text = {
                Text("Importing again would duplicate every class. You can replace the existing ${old.name} with this one. " +
                        "Its attendance records, notes, days off and any classes you added to it will be deleted. You can undo this once.")
            },
            confirmButton = {
                TextButton(onClick = { duplicateOf = null; if (p != null) save(p, old) }) { Text("Replace it") }
            },
            dismissButton = { TextButton(onClick = { duplicateOf = null }) { Text("Cancel") } }
        )
    }
}