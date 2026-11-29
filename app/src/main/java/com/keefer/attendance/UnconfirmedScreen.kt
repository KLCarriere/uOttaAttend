package com.keefer.attendance

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.keefer.attendance.data.AppDatabase
import com.keefer.attendance.data.AttendanceStatus
import com.keefer.attendance.data.Course
import com.keefer.attendance.data.Occurrence
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

private val CONFIRM_DATE_FMT = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.ENGLISH)

/**
 * Classes that ended but haven't been answered yet. Two tabs: "To confirm", and "Ignored" (hidden from the
 * main list; you can still confirm them here or by tapping them on the calendar).
 */
@Composable
fun UnconfirmedScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val dao = remember { AppDatabase.get(ctx).dao() }
    val scope = rememberCoroutineScope()
    val pending by remember { dao.unconfirmed() }.collectAsState(initial = emptyList())
    val ignored by remember { dao.ignoredUnconfirmed() }.collectAsState(initial = emptyList())
    val courses by remember { dao.allCourses() }.collectAsState(initial = emptyList())
    var tab by remember { mutableStateOf(0) }                      // 0 = to confirm, 1 = ignored
    var newestFirst by remember { mutableStateOf(false) }
    var grouped by remember { mutableStateOf(true) }
    var courseFilter by remember { mutableStateOf<Long?>(null) }
    var confirmAll by remember { mutableStateOf<Long?>(null) }     // course awaiting "all attended" confirmation
    val listState = rememberLazyListState()
    LaunchedEffect(tab, newestFirst, grouped, courseFilter) { listState.scrollToItem(0) }   // each change starts at the top

    val source = if (tab == 0) pending else ignored
    val shown = source
        .filter { courseFilter == null || it.courseId == courseFilter }
        .let { l ->
            if (newestFirst) l.sortedWith(compareByDescending<Occurrence> { it.date }.thenByDescending { it.startTime })
            else l.sortedWith(compareBy<Occurrence>({ it.date }, { it.startTime }))
        }

    fun answer(o: Occurrence, st: AttendanceStatus) {
        scope.launch { History.record(ctx, "Marked ${st.name.lowercase()}") { dao.setStatus(o.id, st) } }
    }
    fun setIgnored(o: Occurrence, value: Boolean) {
        scope.launch {
            History.record(ctx, if (value) "Ignored class" else "Un-ignored class") { dao.setIgnored(o.id, value) }
        }
    }

    @Composable
    fun ItemCard(o: Occurrence, showCourse: Boolean) = ConfirmRow(
        o, courses.firstOrNull { it.id == o.courseId }, showCourse, ignoredTab = tab == 1,
        onYes = { answer(o, AttendanceStatus.ATTENDED) },
        onNo = { answer(o, AttendanceStatus.MISSED) },
        onReview = { answer(o, AttendanceStatus.REVIEW) },
        onIgnore = { setIgnored(o, tab == 0) }
    )

    Column(Modifier.fillMaxSize().systemBarsPadding().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Back") }
            Text("Confirm", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.weight(1f))
            UndoRedoButtons(compact = true)
        }
        TabRow(selectedTabIndex = tab) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("To confirm (${pending.size})") })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Ignored (${ignored.size})") })
        }
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(!newestFirst, { newestFirst = false }, { Text("Oldest first") })
            FilterChip(newestFirst, { newestFirst = true }, { Text("Newest first") })
            FilterChip(grouped, { grouped = !grouped }, { Text("Group by course") })
        }
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(courseFilter == null, { courseFilter = null }, { Text("All courses") })
            courses.forEach { c ->
                FilterChip(courseFilter == c.id, { courseFilter = c.id }, { Text(c.code) })
            }
        }
        if (source.isEmpty()) {
            Text(
                if (tab == 0) "All caught up. Nothing to confirm."
                else "Nothing ignored. Ignored classes show a 🔕 on the calendar, and you can still confirm them there.",
                Modifier.padding(8.dp)
            )
        }

        LazyColumn(Modifier.weight(1f).padding(top = 8.dp), state = listState, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (grouped) {
                shown.groupBy { it.courseId }.forEach { (cid, list) ->
                    item(key = "h$cid") {
                        val c = courses.firstOrNull { it.id == cid }
                        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "${c?.code ?: ""} · ${list.size} ${if (tab == 0) "to confirm" else "ignored"}", Modifier.weight(1f),
                                style = MaterialTheme.typography.titleMedium,
                                color = Color(c?.colorArgb ?: 0xFF888888.toInt())
                            )
                            if (tab == 0) TextButton(onClick = { confirmAll = cid }) { Text("All attended") }
                        }
                    }
                    items(list, key = { it.id }) { o -> ItemCard(o, showCourse = false) }
                }
            } else {
                items(shown, key = { it.id }) { o -> ItemCard(o, showCourse = true) }
            }
        }
    }

    confirmAll?.let { cid ->
        val n = pending.count { it.courseId == cid }
        val code = courses.firstOrNull { it.id == cid }?.code ?: ""
        AlertDialog(
            onDismissRequest = { confirmAll = null },
            title = { Text("Mark all attended?") },
            text = { Text("This marks all $n unconfirmed $code classes as attended (ignored ones are left alone). You can still change any of them later from the calendar.") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch { History.record(ctx, "Marked all attended") { dao.markAllUnconfirmed(cid, AttendanceStatus.ATTENDED) } }
                    confirmAll = null
                }) { Text("Yes, mark $n") }
            },
            dismissButton = { TextButton(onClick = { confirmAll = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun ConfirmRow(
    o: Occurrence, c: Course?, showCourse: Boolean, ignoredTab: Boolean,
    onYes: () -> Unit, onNo: () -> Unit, onReview: () -> Unit, onIgnore: () -> Unit
) {
    val accent = Color(c?.colorArgb ?: 0xFF888888.toInt())
    val days = ChronoUnit.DAYS.between(o.date, LocalDate.now())
    val ago = when { days <= 0L -> "today"; days == 1L -> "yesterday"; else -> "$days days ago" }

    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.height(IntrinsicSize.Min)) {
            Box(Modifier.width(5.dp).fillMaxHeight().background(accent))
            Column(Modifier.weight(1f).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TypeChip(o.component)
                    if (showCourse) Text("  ${c?.code ?: ""}", color = accent, style = MaterialTheme.typography.labelLarge)
                }
                Text(o.date.format(CONFIRM_DATE_FMT) + " · ${o.startTime}–${o.endTime}", style = MaterialTheme.typography.titleSmall)
                Text("$ago · ${o.title.substringAfter(" - ")}", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onYes, modifier = Modifier.weight(1f)) { Text("✓ Attended") }
                    OutlinedButton(onClick = onNo, modifier = Modifier.weight(1f)) { Text("✗ Missed") }
                }
                FilledTonalButton(onClick = onReview, modifier = Modifier.fillMaxWidth()) { Text("🔁 Attended, need to review") }
                TextButton(onClick = onIgnore) {
                    Text(if (ignoredTab) "Move back to To confirm" else "🔕 Ignore for now")
                }
            }
        }
    }
}