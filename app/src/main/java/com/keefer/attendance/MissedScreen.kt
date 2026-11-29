package com.keefer.attendance

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.keefer.attendance.data.AppDatabase
import com.keefer.attendance.data.AttendanceStatus
import com.keefer.attendance.data.Component
import com.keefer.attendance.data.Course
import com.keefer.attendance.data.Occurrence
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

private val PRIORITY_LABELS = listOf("None", "Low", "Medium", "High")
private val DATE_FMT = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.ENGLISH)

/** Missed classes still to catch up on. Sort by date or priority; group by course or one timeline. */
@Composable
fun MissedScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val dao = remember { AppDatabase.get(ctx).dao() }
    val scope = rememberCoroutineScope()
    val missed by remember { dao.missedToCatchUp() }.collectAsState(initial = emptyList())
    val courses by remember { dao.allCourses() }.collectAsState(initial = emptyList())
    var sort by remember { mutableStateOf(0) }          // 0 oldest, 1 newest, 2 priority
    var grouped by remember { mutableStateOf(true) }
    var kind by remember { mutableStateOf(0) }          // 0 all, 1 missed only, 2 review only
    val listState = rememberLazyListState()
    LaunchedEffect(sort, grouped) { listState.scrollToItem(0) }   // each filter starts at the top

    val shown = missed.filter {
        kind == 0 || (kind == 1 && it.status == AttendanceStatus.MISSED) || (kind == 2 && it.status == AttendanceStatus.REVIEW)
    }
    val sorted = when (sort) {
        0 -> shown.sortedWith(compareBy<Occurrence>({ it.date }, { it.startTime }))
        1 -> shown.sortedWith(compareByDescending<Occurrence> { it.date }.thenByDescending { it.startTime })
        else -> shown.sortedWith(compareByDescending<Occurrence> { it.priority }.thenBy { it.date }.thenBy { it.startTime })
    }

    @Composable
    fun ItemRow(o: Occurrence, showCourse: Boolean) = MissedRow(
        o, courses.firstOrNull { it.id == o.courseId }, showCourse,
        onNote = { t -> scope.launch { dao.setNote(o.id, t) } },
        onPriority = { p -> scope.launch { History.record(ctx, "Changed priority") { dao.setPriority(o.id, p) } } },
        onDone = { scope.launch { History.record(ctx, "Caught up") { dao.setCaughtUp(o.id, true) } } }
    )

    Column(Modifier.fillMaxSize().systemBarsPadding().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Back") }
            Text("Catch up (${missed.size})", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.weight(1f))
            UndoRedoButtons(compact = true)
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(sort == 0, { sort = 0 }, { Text("Oldest first") })
            FilterChip(sort == 1, { sort = 1 }, { Text("Newest first") })
            FilterChip(sort == 2, { sort = 2 }, { Text("Priority") })
            FilterChip(grouped, { grouped = !grouped }, { Text("Group by course") })
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(kind == 0, { kind = 0 }, { Text("All") })
            FilterChip(kind == 1, { kind = 1 }, { Text("Missed (${missed.count { it.status == AttendanceStatus.MISSED }})") })
            FilterChip(kind == 2, { kind = 2 }, { Text("Review (${missed.count { it.status == AttendanceStatus.REVIEW }})") })
        }
        if (shown.isEmpty()) Text("Nothing to catch up on.", Modifier.padding(8.dp))
        LazyColumn(Modifier.weight(1f).padding(top = 8.dp), state = listState, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (grouped) {
                sorted.groupBy { it.courseId }.forEach { (cid, list) ->
                    item(key = "h$cid") {
                        val c = courses.firstOrNull { it.id == cid }
                        Text("${c?.code ?: ""} · ${list.size} to catch up", style = MaterialTheme.typography.titleMedium,
                            color = Color(c?.colorArgb ?: 0xFF888888.toInt()), modifier = Modifier.padding(top = 6.dp))
                    }
                    items(list, key = { it.id }) { o -> ItemRow(o, showCourse = false) }
                }
            } else {
                items(sorted, key = { it.id }) { o -> ItemRow(o, showCourse = true) }
            }
        }
    }
}

@Composable
internal fun TypeChip(c: Component) {
    val (label, color) = when (c) {
        Component.LECTURE -> "📖 Lecture" to Color(0xFF0A84FF)
        Component.LABORATORY -> "🧪 Lab" to Color(0xFF30D158)
        Component.TUTORIAL -> "✏️ Tutorial" to Color(0xFFFF9F0A)
        else -> "Other" to Color.Gray
    }
    Text(label, fontSize = 12.sp, color = color,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.18f))
            .padding(horizontal = 10.dp, vertical = 3.dp))
}

@Composable
private fun MissedRow(
    o: Occurrence, course: Course?, showCourse: Boolean,
    onNote: (String) -> Unit, onPriority: (Int) -> Unit, onDone: () -> Unit
) {
    var note by remember(o.id) { mutableStateOf(o.note) }
    var menu by remember { mutableStateOf(false) }
    val accent = Color(course?.colorArgb ?: 0xFF888888.toInt())
    val days = ChronoUnit.DAYS.between(o.date, LocalDate.now())
    val ago = when { days <= 0L -> "today"; days == 1L -> "yesterday"; else -> "$days days ago" }

    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.height(IntrinsicSize.Min)) {
            Box(Modifier.width(5.dp).fillMaxHeight().background(accent))
            Column(Modifier.weight(1f).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TypeChip(o.component)
                    Text(if (o.status == AttendanceStatus.REVIEW) "  🔁 Review" else "  ❌ Missed", style = MaterialTheme.typography.labelMedium)
                    if (showCourse) Text("  ${course?.code ?: ""}", color = accent, style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.weight(1f))
                    if (o.priority > 0) Text("!".repeat(o.priority), color = Color(0xFFFF9F0A), fontWeight = FontWeight.Bold)
                }
                Text(o.date.format(DATE_FMT) + " · ${o.startTime}–${o.endTime}", style = MaterialTheme.typography.titleSmall)
                Text("$ago · ${o.title.substringAfter(" - ")}", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = note, onValueChange = { note = it; onNote(it) },
                    label = { Text("Notes (e.g. watch recording)") }, modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = onDone) { Text(if (o.status == AttendanceStatus.REVIEW) "Reviewed" else "Caught up") }
                    Spacer(Modifier.weight(1f))
                    Box {
                        OutlinedButton(onClick = { menu = true }) { Text("Priority: ${PRIORITY_LABELS[o.priority]} ▾") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            PRIORITY_LABELS.forEachIndexed { i, l ->
                                DropdownMenuItem(text = { Text(l) }, onClick = { onPriority(i); menu = false })
                            }
                        }
                    }
                }
            }
        }
    }
}