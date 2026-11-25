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
import com.keefer.attendance.data.Component
import com.keefer.attendance.data.Course
import com.keefer.attendance.data.MissLimit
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
    var deletingCourse by remember { mutableStateOf<Course?>(null) }
    var limitsFor by remember { mutableStateOf<Course?>(null) }
    val limits by remember { dao.missLimits() }.collectAsState(initial = emptyList())
    var deletingTerm by remember { mutableStateOf<Term?>(null) }
    val terms by remember { dao.terms() }.collectAsState(initial = emptyList())

    Column(
        Modifier.fillMaxSize().systemBarsPadding().padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Back") }
            Text("Courses", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.weight(1f))
            UndoRedoButtons(compact = true)
        }
        Button(onClick = { adding = true }) { Text("+ New course") }
        Text("Renaming or recoloring a course updates every class, event and list that shows it.")
        if (courses.isEmpty()) Text("No courses yet. Import your schedule from Settings.")
        courses.forEach { c ->
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(5.dp).fillMaxHeight().background(Color(c.colorArgb)))
                    Column(Modifier.weight(1f).padding(12.dp)) {
                        Text(c.code, style = MaterialTheme.typography.titleMedium)
                        Text(c.title, style = MaterialTheme.typography.bodyMedium)
                        val mine = limits.filter { it.courseId == c.id }
                        Text(
                            if (mine.isEmpty()) "No miss limit" else "Miss limit: " + mine.joinToString(" · ") { "${it.label()} ${it.maxMisses}" },
                            style = MaterialTheme.typography.bodySmall
                        )
                        TextButton(onClick = { limitsFor = c }) { Text("Miss limits…") }
                    }
                    TextButton(onClick = { editing = c }) { Text("Edit") }
                    TextButton(onClick = { deletingCourse = c }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                }
            }
        }
        if (terms.isNotEmpty()) Text("Semesters", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
        terms.forEach { t ->
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(start = 12.dp, top = 4.dp, bottom = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(t.name, style = MaterialTheme.typography.titleSmall)
                        Text("${t.startDate} – ${t.endDate}", style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { deletingTerm = t }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }

    editing?.let { c ->
        var code by remember(c.id) { mutableStateOf(c.code) }
        var title by remember(c.id) { mutableStateOf(c.title) }
        var color by remember(c.id) { mutableStateOf(c.colorArgb) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Edit course") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(code, { code = it }, singleLine = true, label = { Text("Course code") })
                    OutlinedTextField(title, { title = it }, singleLine = true, label = { Text("Course name") })
                    Text("Color", style = MaterialTheme.typography.titleSmall)
                    ColorRow(color) { color = it }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = code.isNotBlank(),
                    onClick = {
                        val newCode = code.trim().replace(" - ", "-")
                        val newTitle = title.trim()
                        scope.launch(Dispatchers.IO) {
                            History.record(ctx, "Edited course") {
                                dao.updateCourse(c.id, newCode, newTitle)
                                if (color != c.colorArgb) dao.setCourseColor(c.id, color)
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

    limitsFor?.let { c ->
        LimitsDialog(c, limits.filter { it.courseId == c.id }, onDismiss = { limitsFor = null }) { list ->
            scope.launch(Dispatchers.IO) {
                History.record(ctx, "Changed miss limits") { dao.deleteLimitsFor(c.id); list.forEach { dao.insertMissLimit(it) } }
            }
            limitsFor = null
        }
    }

    deletingCourse?.let { c ->
        AlertDialog(
            onDismissRequest = { deletingCourse = null },
            title = { Text("Delete ${c.code}?") },
            text = { Text("This deletes the course and ALL its classes, attendance records and notes. You can undo it right away from the ↶ button.") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch(Dispatchers.IO) { History.record(ctx, "Deleted course") { dao.deleteCourse(c.id) }; Scheduler.run(ctx) }
                    deletingCourse = null
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deletingCourse = null }) { Text("Cancel") } }
        )
    }
    deletingTerm?.let { t ->
        AlertDialog(
            onDismissRequest = { deletingTerm = null },
            title = { Text("Delete ${t.name}?") },
            text = { Text("This deletes the whole semester: every course, class, attendance record, note and day off in it. You can undo it right away from the ↶ button.") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch(Dispatchers.IO) { History.record(ctx, "Deleted semester") { dao.deleteTerm(t.id) }; Scheduler.run(ctx) }
                    deletingTerm = null
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deletingTerm = null }) { Text("Cancel") } }
        )
    }

    if (adding) NewCourseDialog(
        terms = terms, usedColors = courses.map { it.colorArgb }, onDismiss = { adding = false },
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

/** A row of color circles; the chosen one has a ring. */
@Composable
private fun ColorRow(selected: Int, onPick: (Int) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SWATCHES.forEach { c ->
            Box(
                Modifier.size(32.dp).clip(CircleShape).background(Color(c))
                    .then(if (c == selected) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier)
                    .clickable { onPick(c) }
            )
        }
    }
}

/** Create a course by hand: code, name, color, and which semester it belongs to (or a new one). */
@Composable
private fun NewCourseDialog(
    terms: List<Term>, usedColors: List<Int>, onDismiss: () -> Unit,
    onSave: (String, String, Int, Long?, Term?) -> Unit
) {
    val ctx = LocalContext.current
    var code by remember { mutableStateOf("") }
    var title by remember { mutableStateOf("") }
    var color by remember { mutableStateOf(SWATCHES.firstOrNull { it !in usedColors } ?: SWATCHES[0]) }   // first color no course uses yet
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
                ColorRow(color) { color = it }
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

private class RuleDraft(val types: Set<Component>, val max: Int)

/** Edit a course's miss limits: each limit covers one or more class types; a type can be in only one limit. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LimitsDialog(course: Course, existing: List<MissLimit>, onDismiss: () -> Unit, onSave: (List<MissLimit>) -> Unit) {
    var rules by remember(course.id) { mutableStateOf(existing.map { RuleDraft(it.types(), it.maxMisses) }) }
    val all = listOf(Component.LECTURE to "Lecture", Component.LABORATORY to "Lab", Component.TUTORIAL to "Tutorial", Component.OTHER to "Other")
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Miss limits · ${course.code}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Give a type its own limit, or tick several types to share one (e.g. Lecture + Tutorial: 5). " +
                            "A type can be in only one limit. Missed classes you've caught up on still count.",
                    style = MaterialTheme.typography.bodySmall
                )
                if (rules.isEmpty()) Text("No limits set.")
                rules.forEachIndexed { i, r ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                all.forEach { (comp, label) ->
                                    FilterChip(comp in r.types, {
                                        rules = rules.mapIndexed { j, o ->
                                            when {
                                                j == i -> RuleDraft(if (comp in o.types) o.types - comp else o.types + comp, o.max)
                                                comp !in r.types && comp in o.types -> RuleDraft(o.types - comp, o.max)   // taking a type from another limit
                                                else -> o
                                            }
                                        }
                                    }, { Text(label) })
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Max:")
                                TextButton(onClick = { rules = rules.mapIndexed { j, o -> if (j == i) RuleDraft(o.types, (o.max - 1).coerceAtLeast(1)) else o } }) { Text("−") }
                                Text("${r.max}", style = MaterialTheme.typography.titleMedium)
                                TextButton(onClick = { rules = rules.mapIndexed { j, o -> if (j == i) RuleDraft(o.types, (o.max + 1).coerceAtMost(99)) else o } }) { Text("+") }
                                Spacer(Modifier.weight(1f))
                                TextButton(onClick = { rules = rules.filterIndexed { j, _ -> j != i } }) { Text("Remove", color = MaterialTheme.colorScheme.error, maxLines = 1, softWrap = false) }
                            }
                        }
                    }
                }
                if (rules.any { it.types.isEmpty() }) Text("Pick at least one type for each limit.", color = MaterialTheme.colorScheme.error)
                OutlinedButton(onClick = {
                    val free = all.firstOrNull { (c, _) -> rules.none { c in it.types } }?.first
                    rules = rules + RuleDraft(setOfNotNull(free), 3)
                }) { Text("+ Add a limit") }
            }
        },
        confirmButton = {
            TextButton(
                enabled = rules.all { it.types.isNotEmpty() },
                onClick = { onSave(rules.map { MissLimit(courseId = course.id, components = encodeTypes(it.types), maxMisses = it.max) }) }
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}