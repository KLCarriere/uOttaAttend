package com.keefer.attendance

import android.app.DatePickerDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import com.keefer.attendance.data.Term
import java.time.LocalDate
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.keefer.attendance.data.AppDatabase
import com.keefer.attendance.data.Course
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Rename a whole course: its code (ELG 3136) and its name (Electronics II). */
@Composable
fun CoursesScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val dao = remember { AppDatabase.get(ctx).dao() }
    val scope = rememberCoroutineScope()
    val courses by remember { dao.allCourses() }.collectAsState(initial = emptyList())
    var editing by remember { mutableStateOf<Course?>(null) }
    var adding by remember { mutableStateOf(false) }
    val terms by remember { dao.terms() }.collectAsState(initial = emptyList())

    Column(
        Modifier.fillMaxSize().systemBarsPadding().padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Back") }
            Text("Courses", style = MaterialTheme.typography.titleLarge)
        }
        Button(onClick = { adding = true }) { Text("+ New course") }
        Text("Renaming a course updates every class, event and list that shows it.")
        if (courses.isEmpty()) Text("No courses yet. Import your schedule from Settings.")
        courses.forEach { c ->
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(5.dp).fillMaxHeight().background(Color(c.colorArgb)))
                    Column(Modifier.weight(1f).padding(12.dp)) {
                        Text(c.code, style = MaterialTheme.typography.titleMedium)
                        Text(c.title, style = MaterialTheme.typography.bodyMedium)
                    }
                    TextButton(onClick = { editing = c }) { Text("Rename") }
                }
            }
        }
    }

    editing?.let { c ->
        var code by remember(c.id) { mutableStateOf(c.code) }
        var title by remember(c.id) { mutableStateOf(c.title) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Rename course") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(code, { code = it }, singleLine = true, label = { Text("Course code") })
                    OutlinedTextField(title, { title = it }, singleLine = true, label = { Text("Course name") })
                }
            },
            confirmButton = {
                TextButton(
                    enabled = code.isNotBlank(),
                    onClick = {
                        val newCode = code.trim().replace(" - ", "-")
                        val newTitle = title.trim()
                        scope.launch(Dispatchers.IO) {
                            History.record(ctx, "Renamed course") {
                                dao.updateCourse(c.id, newCode, newTitle)
                                if (newCode != c.code) dao.renameCourseInTitles(c.id, c.code, newCode)
                            }
                        }
                        editing = null
                    }
                ) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } }
        )
    }

    if (adding) NewCourseDialog(
        terms = terms, onDismiss = { adding = false },
        onSave = { code, title, color, tid, newTerm ->
            scope.launch(Dispatchers.IO) {
                History.record(ctx, "Added course") {
                    val termId = newTerm?.let { dao.insertTerm(it) } ?: tid ?: return@record
                    dao.insertCourse(Course(termId = termId, code = code, title = title, colorArgb = color))
                }
            }
            adding = false
        }
    )
}

private val SWATCHES = listOf(
    0xFFFF9F0A, 0xFF0A84FF, 0xFFFF453A, 0xFF30D158, 0xFFBF5AF2, 0xFF64D2FF, 0xFFFFD60A, 0xFFFF375F
).map { it.toInt() }

/** Create a course by hand: code, name, color, and which semester it belongs to (or a new one). */
@Composable
private fun NewCourseDialog(
    terms: List<Term>, onDismiss: () -> Unit,
    onSave: (String, String, Int, Long?, Term?) -> Unit
) {
    val ctx = LocalContext.current
    var code by remember { mutableStateOf("") }
    var title by remember { mutableStateOf("") }
    var color by remember { mutableStateOf(SWATCHES[0]) }
    var termId by remember { mutableStateOf(terms.firstOrNull()?.id) }
    var newTerm by remember { mutableStateOf(terms.isEmpty()) }
    var tName by remember { mutableStateOf("My semester") }
    var tStart by remember { mutableStateOf(LocalDate.now()) }
    var tEnd by remember { mutableStateOf(LocalDate.now().plusWeeks(14)) }
    fun pick(initial: LocalDate, done: (LocalDate) -> Unit) {
        DatePickerDialog(ctx, { _, y, m, d -> done(LocalDate.of(y, m + 1, d)) },
            initial.year, initial.monthValue - 1, initial.dayOfMonth).show()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New course") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(code, { code = it }, singleLine = true, label = { Text("Course code (e.g. MAT 1320)") })
                OutlinedTextField(title, { title = it }, singleLine = true, label = { Text("Course name") })
                Text("Color", style = MaterialTheme.typography.titleSmall)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SWATCHES.forEach { c ->
                        Box(
                            Modifier.size(32.dp).clip(CircleShape).background(Color(c))
                                .then(if (c == color) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier)
                                .clickable { color = c }
                        )
                    }
                }
                Text("Semester", style = MaterialTheme.typography.titleSmall)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    terms.forEach { t -> FilterChip(!newTerm && termId == t.id, { newTerm = false; termId = t.id }, { Text(t.name) }) }
                    FilterChip(newTerm, { newTerm = true }, { Text("New semester") })
                }
                if (newTerm) {
                    OutlinedTextField(tName, { tName = it }, singleLine = true, label = { Text("Semester name") })
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { pick(tStart) { tStart = it } }, modifier = Modifier.weight(1f)) { Text("Starts $tStart") }
                        OutlinedButton(onClick = { pick(tEnd) { tEnd = it } }, modifier = Modifier.weight(1f)) { Text("Ends $tEnd") }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = code.isNotBlank() && (!newTerm || (tName.isNotBlank() && !tEnd.isBefore(tStart))),
                onClick = {
                    onSave(
                        code.trim().replace(" - ", "-"), title.trim(), color,
                        if (newTerm) null else termId,
                        if (newTerm) Term(name = tName.trim(), startDate = tStart, endDate = tEnd) else null
                    )
                }
            ) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}