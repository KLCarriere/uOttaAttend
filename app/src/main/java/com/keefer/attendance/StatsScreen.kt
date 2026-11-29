package com.keefer.attendance

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import com.keefer.attendance.data.AttendanceStatus
import com.keefer.attendance.data.Component
import com.keefer.attendance.data.Course
import com.keefer.attendance.data.Occurrence
import kotlinx.coroutines.flow.flowOf

/** Attended / missed numbers for a group of classes. Cancelled and upcoming classes don't count. */
private class Counts(val attended: Int, val missed: Int, val review: Int, val caughtUp: Int, val toConfirm: Int) {
    val decided get() = attended + missed + review   // missed / review include classes you've since caught up on
    /** Score: Attended 100%, Review 50%, Missed 0%. */
    val percent get() = if (decided == 0) null else (attended * 100 + review * 50) / decided
}

private fun List<Occurrence>.counts() = Counts(
    attended = count { it.status == AttendanceStatus.ATTENDED },
    missed = count { it.status == AttendanceStatus.MISSED },
    review = count { it.status == AttendanceStatus.REVIEW },
    caughtUp = count { (it.status == AttendanceStatus.MISSED || it.status == AttendanceStatus.REVIEW) && it.caughtUp },
    toConfirm = count { it.status == AttendanceStatus.UNCONFIRMED && !it.ignored }
)

private fun pctColor(p: Int?) = when {
    p == null -> Color.Gray
    p >= 85 -> Color(0xFF30D158)
    p >= 70 -> Color(0xFFFF9F0A)
    else -> Color(0xFFFF453A)
}

@Composable
fun StatsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val dao = remember { AppDatabase.get(ctx).dao() }
    val terms by remember { dao.terms() }.collectAsState(initial = emptyList())
    var selected by remember { mutableStateOf<Long?>(null) }
    val term = terms.firstOrNull { it.id == selected } ?: terms.firstOrNull()
    val allOcc by remember(term?.id) {
        term?.let { dao.occurrencesForTerm(it.id) } ?: flowOf(emptyList<Occurrence>())
    }.collectAsState(initial = emptyList())
    val occ = allOcc.filter { it.title != "TEST CLASS" }   // the debug test class never counts
    val limits by remember { dao.missLimits() }.collectAsState(initial = emptyList())
    val courses by remember(term?.id) {
        term?.let { dao.courses(it.id) } ?: flowOf(emptyList<Course>())
    }.collectAsState(initial = emptyList())

    Column(
        Modifier.fillMaxSize().systemBarsPadding().padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Back") }
            Text("Attendance stats", style = MaterialTheme.typography.titleLarge)
        }
        if (terms.size > 1) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                terms.forEach { t -> FilterChip(term?.id == t.id, { selected = t.id }, { Text(t.name) }) }
            }
        }
        if (occ.isEmpty()) Text("No classes yet. Import your schedule from Settings.")

        if (occ.isNotEmpty()) {
            Text("Score: Attended 100%, Review 50%, Missed 0%. Cancelled and ignored classes aren't counted.", style = MaterialTheme.typography.bodySmall)
            StatCard("Overall", Color(0xFF8E8E93), occ.counts(), big = true) {}
            courses.forEach { c ->
                val mine = occ.filter { it.courseId == c.id }
                StatCard("${c.code}  ${c.title}", Color(c.colorArgb), mine.counts(), big = false) {
                    LimitLines(limitUsage(limits.filter { it.courseId == c.id }, mine))
                    listOf(
                        "📖 Lectures" to Component.LECTURE,
                        "🧪 Labs" to Component.LABORATORY,
                        "✏️ Tutorials" to Component.TUTORIAL,
                        "Midterms, quizzes, other" to Component.OTHER
                    ).forEach { (label, comp) ->
                        val k = mine.filter { it.component == comp }.counts()
                        if (k.decided + k.toConfirm > 0) StatRow(label, k)
                    }
                }
            }
        }
    }
}

@Composable
private fun StatCard(title: String, accent: Color, k: Counts, big: Boolean, rows: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.height(IntrinsicSize.Min)) {
            Box(Modifier.width(5.dp).fillMaxHeight().background(accent))
            Column(Modifier.weight(1f).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    Text(
                        k.percent?.let { "$it%" } ?: "–",
                        style = if (big) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleLarge,
                        color = pctColor(k.percent)
                    )
                }
                LinearProgressIndicator(
                    progress = { (k.percent ?: 0) / 100f }, color = pctColor(k.percent),
                    modifier = Modifier.fillMaxWidth()
                )
                Text(summary(k), style = MaterialTheme.typography.bodySmall)
                rows()
            }
        }
    }
}

@Composable
private fun StatRow(label: String, k: Counts) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(
                "${k.attended}/${k.decided}" + (if (k.review > 0) " (+${k.review} review)" else "") + (k.percent?.let { " · $it%" } ?: ""),
                style = MaterialTheme.typography.bodyMedium, color = pctColor(k.percent)
            )
        }
        LinearProgressIndicator(
            progress = { (k.percent ?: 0) / 100f }, color = pctColor(k.percent),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

private fun summary(k: Counts): String {
    val parts = mutableListOf("${k.attended} attended")
    if (k.review > 0) parts += "${k.review} review"
    parts += "${k.missed} missed"
    if (k.caughtUp > 0) parts += "${k.caughtUp} caught up"
    if (k.toConfirm > 0) parts += "${k.toConfirm} to confirm"
    return parts.joinToString(" · ")
}