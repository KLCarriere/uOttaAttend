package com.keefer.attendance

import android.content.res.Configuration
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.keefer.attendance.data.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale

private val BASE_HOUR_H = 56.dp     // multiplied by the zoom setting
private val GUTTER = 32.dp         // width of the hour labels on the left
private val DAY_TITLE = DateTimeFormatter.ofPattern("EEEE, MMM d, yyyy", Locale.ENGLISH)
/** The grid shows at least 8 am to 9 pm; it grows if any class starts earlier or ends later. */
private const val MIN_FIRST_HOUR = 8
private const val MIN_LAST_HOUR = 21

// ---------- pager: one page per day / week / month, so neighbours slide in while you swipe ----------

private const val CENTER = 1000
private const val PAGES = 2001
private val ANCHOR: LocalDate = LocalDate.now()
/** First day of the week (a setting); CalendarScreen refreshes it each time it opens. */
private var weekFirst: DayOfWeek = DayOfWeek.SUNDAY
private fun anchorWeek(): LocalDate = ANCHOR.with(TemporalAdjusters.previousOrSame(weekFirst))
private val ANCHOR_MONTH: LocalDate = ANCHOR.withDayOfMonth(1)

private fun pageOf(d: LocalDate, view: Int): Int = CENTER + when (view) {
    0 -> ChronoUnit.DAYS.between(ANCHOR, d)
    1 -> ChronoUnit.WEEKS.between(anchorWeek(), d.with(TemporalAdjusters.previousOrSame(weekFirst)))
    else -> ChronoUnit.MONTHS.between(ANCHOR_MONTH, d.withDayOfMonth(1))
}.toInt()

private fun dateOf(page: Int, view: Int): LocalDate = when (view) {
    0 -> ANCHOR.plusDays((page - CENTER).toLong())
    1 -> anchorWeek().plusWeeks((page - CENTER).toLong()).plusDays(3)        // middle of that week
    else -> ANCHOR_MONTH.plusMonths((page - CENTER).toLong()).plusDays(14)  // middle of that month
}

@Composable
fun CalendarScreen(
    focus: MutableState<LocalDate>, mode: MutableState<Int>,
    onSettings: () -> Unit, onConfirm: () -> Unit, onMissed: () -> Unit,
    onAdd: () -> Unit, onEdit: (Long) -> Unit, onStats: () -> Unit
) {
    val ctx = LocalContext.current
    weekFirst = remember { Prefs.weekStart(ctx) }   // read before any page is computed
    val hoursMode = remember { Prefs.hoursMode(ctx) }   // 0 standard, 1 fit my classes, 2 all 24 hours
    val dao = remember { AppDatabase.get(ctx).dao() }
    var day by focus      // focused date: lives in MainActivity so it survives leaving this screen
    var view by mode      // 0 = day, 1 = week, 2 = month
    val courses by remember { dao.allCourses() }.collectAsState(initial = emptyList())
    val colorOf = courses.associate { it.id to it.colorArgb }
    val today = LocalDate.now()
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf<Occurrence?>(null) }
    var confirmDelete by remember { mutableStateOf<Occurrence?>(null) }
    var zoom by remember { mutableStateOf(Prefs.zoom(ctx)) }
    val hourH = BASE_HOUR_H * zoom
    fun setZoom(z: Float) { zoom = z.coerceIn(0.8f, 2.0f); Prefs.setZoom(ctx, zoom) }
    var textScale by remember { mutableStateOf(Prefs.textScale(ctx)) }
    fun setText(v: Float) { textScale = (Math.round(v * 10) / 10f).coerceIn(0.5f, 1.3f); Prefs.setTextScale(ctx, textScale) }
    val density = LocalDensity.current
    var nowTime by remember { mutableStateOf(LocalTime.now()) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); nowTime = LocalTime.now() } }   // moves the red "now" line
    val exams by remember { dao.nextExams(LocalDate.now()) }.collectAsState(initial = emptyList())
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val vScroll = rememberScrollState()   // shared, so the time of day you scrolled to stays when you swipe
    val earliest by remember { dao.earliestStart() }.collectAsState(initial = "loading")
    val latest by remember { dao.latestEnd() }.collectAsState(initial = "loading")
    val loaded = earliest != "loading" && latest != "loading"
    val earlyH = earliest?.takeIf { it != "loading" }?.let { LocalTime.parse(it).hour }
    val lateH = latest?.takeIf { it != "loading" }?.let { LocalTime.parse(it).let { t -> t.hour + if (t.minute > 0) 1 else 0 } }
    val firstHour = when (hoursMode) {
        2 -> 0
        1 -> earlyH ?: MIN_FIRST_HOUR                       // exactly where your first class starts
        else -> minOf(MIN_FIRST_HOUR, earlyH ?: MIN_FIRST_HOUR)
    }
    val lastHour = when (hoursMode) {
        2 -> 24
        1 -> maxOf(lateH ?: MIN_LAST_HOUR, firstHour + 1)   // exactly where your last class ends
        else -> maxOf(MIN_LAST_HOUR, lateH ?: MIN_LAST_HOUR)
    }.coerceAtMost(24)
    var scrolled by remember { mutableStateOf(false) }
    val targetPx = (((MIN_FIRST_HOUR - firstHour) * BASE_HOUR_H.value * zoom * density.density).toInt()).coerceAtLeast(0)
    LaunchedEffect(loaded, targetPx, vScroll.maxValue) {   // grid starts before 8 am -> open at 8 am, once the taller grid is measured
        if (loaded && !scrolled && vScroll.maxValue >= targetPx) { scrolled = true; vScroll.scrollTo(targetPx) }
    }
    val pagerState = key(view) { rememberPagerState(initialPage = pageOf(day, view)) { PAGES } }

    LaunchedEffect(pagerState) {   // a swipe finished -> update the focused date
        snapshotFlow { pagerState.settledPage }.collect { p -> if (p != pageOf(day, view)) day = dateOf(p, view) }
    }
    LaunchedEffect(day, view) {    // date changed elsewhere (Today button...) -> slide to it
        val t = pageOf(day, view)
        if (pagerState.currentPage != t) pagerState.animateScrollToPage(t)
    }
    fun step(dir: Int) {
        scope.launch { pagerState.animateScrollToPage((pagerState.currentPage + dir).coerceIn(0, PAGES - 1)) }
    }

    val title = if (view == 0) day.format(DAY_TITLE)
    else "${day.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)} ${day.year}"
    val navButtons: @Composable () -> Unit = {
        TextButton(onClick = { step(-1) }) { Text("‹") }
        TextButton(onClick = { day = today }) { Text("Today") }
        TextButton(onClick = { step(1) }) { Text("›") }
    }
    val viewChips: @Composable () -> Unit = {
        listOf("Day", "Week", "Month").forEachIndexed { i, label ->
            FilterChip(view == i, { view = i }, { Text(label) })
        }
    }
    val actionButtons: @Composable () -> Unit = {
        UndoRedoButtons()
        TextButton(onClick = onConfirm) { Text("Confirm") }
        TextButton(onClick = onMissed) { Text("Catch up") }
        TextButton(onClick = onStats) { Text("Stats") }
        TextButton(onClick = onSettings) { Text("Settings") }
        TextButton(onClick = onAdd) { Text("+ Add") }
        TextButton(onClick = { setZoom(zoom - 0.2f) }) { Text("Zoom −") }
        TextButton(onClick = { setZoom(zoom + 0.2f) }) { Text("Zoom +") }
        TextButton(onClick = { setText(textScale - 0.1f) }) { Text("Text −") }
        TextButton(onClick = { setText(textScale + 0.1f) }) { Text("Text +") }
    }

    val examChips: @Composable () -> Unit = {
        exams.forEach { o ->
            val n = ChronoUnit.DAYS.between(today, o.date)
            val soon = when { n <= 0L -> "today"; n == 1L -> "tomorrow"; else -> "in $n days" }
            Text(
                "📝 ${o.title.substringBefore(" - ")} ${describe(o).label} · $soon", fontSize = 12.sp, maxLines = 1,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(Color(colorOf[o.courseId] ?: 0xFF888888.toInt()).copy(alpha = 0.25f))
                    .clickable { day = o.date; view = 0 }.padding(horizontal = 10.dp, vertical = 4.dp)
            )
        }
    }

    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        if (landscape) {
            // sideways: everything in ONE scrolling row so the calendar gets the height
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                navButtons()
                viewChips()
                examChips()   // next exams ride along in the same scrolling row
                actionButtons()
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f), maxLines = 1)
                navButtons()
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                viewChips()
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                actionButtons()
            }
        }

        if (!landscape && exams.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) { examChips() }
        }
        HorizontalPager(state = pagerState, modifier = Modifier.weight(1f).fillMaxWidth(), key = { it }) { page ->
            CalendarPage(
                view, dateOf(page, view), vScroll, dao, colorOf, today, hourH, textScale, firstHour, lastHour, nowTime,
                onOpenDay = { d -> day = d; view = 0 }, onSelect = { selected = it }
            )
        }
    }

    // ----- tap a class: change its status -----
    selected?.let { o ->
        fun set(st: AttendanceStatus) {
            scope.launch { History.record(ctx, "Marked ${st.name.lowercase()}") { dao.setStatus(o.id, st) } }
            selected = null
        }
        val reset = if (LocalDateTime.of(o.date, o.endTime).isBefore(LocalDateTime.now()))
            AttendanceStatus.UNCONFIRMED else AttendanceStatus.UPCOMING
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(o.title) },
            text = {
                Column {
                    Text("${o.date}  ${o.startTime}–${o.endTime}\nStatus: ${o.status.name.lowercase()}")
                    TextButton(onClick = { set(AttendanceStatus.ATTENDED) }) { Text("Attended") }
                    TextButton(onClick = { set(AttendanceStatus.REVIEW) }) { Text("Attended, need to review") }
                    TextButton(onClick = { set(AttendanceStatus.MISSED) }) { Text("Missed") }
                    TextButton(onClick = { set(AttendanceStatus.CANCELLED) }) { Text("Class cancelled") }
                    TextButton(onClick = { set(reset) }) { Text("Reset") }
                    if (o.status == AttendanceStatus.UNCONFIRMED) {
                        TextButton(onClick = {
                            scope.launch { History.record(ctx, if (o.ignored) "Un-ignored class" else "Ignored class") { dao.setIgnored(o.id, !o.ignored) } }
                            selected = null
                        }) { Text(if (o.ignored) "Stop ignoring" else "Ignore (hide from Confirm)") }
                    }
                    TextButton(onClick = { selected = null; onEdit(o.id) }) { Text("Edit details") }
                    TextButton(onClick = { confirmDelete = o; selected = null }) { Text("Delete") }
                }
            },
            confirmButton = { TextButton(onClick = { selected = null }) { Text("Close") } }
        )
    }
    confirmDelete?.let { o ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete this class?") },
            text = { Text("${o.title} on ${o.date} will be removed. You can add it back later with + Add.") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch { History.record(ctx, "Deleted class") { dao.deleteOccurrence(o.id) } }
                    confirmDelete = null
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } }
        )
    }
}

/** One page of the pager: a day, a week, or a month, loading its own classes. */
@Composable
private fun CalendarPage(
    view: Int, date: LocalDate, vScroll: ScrollState, dao: AttendanceDao,
    colorOf: Map<Long, Int>, today: LocalDate, hourH: Dp, textScale: Float, firstHour: Int, lastHour: Int, now: LocalTime, onOpenDay: (LocalDate) -> Unit, onSelect: (Occurrence) -> Unit
) {
    val weekStart = date.with(TemporalAdjusters.previousOrSame(weekFirst))
    val days = if (view == 0) listOf(date) else (0..6).map { weekStart.plusDays(it.toLong()) }
    val gridStart = date.withDayOfMonth(1).with(TemporalAdjusters.previousOrSame(weekFirst))
    val from = if (view == 2) gridStart else days.first()
    val to = if (view == 2) gridStart.plusDays(41) else days.last()
    val occ by remember(from, to) { dao.occurrencesBetween(from, to) }.collectAsState(initial = emptyList())

    if (view == 2) {
        MonthGrid(gridStart, date.month, occ, colorOf, today, onDay = onOpenDay, modifier = Modifier.fillMaxSize())
        return
    }
    Column(Modifier.fillMaxSize()) {
        // ----- day headers (tap one to open that day) -----
        Row(Modifier.fillMaxWidth()) {
            Spacer(Modifier.width(GUTTER))
            for (d in days) {
                Text(
                    d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH) + "\n" + d.dayOfMonth,
                    Modifier.weight(1f).clickable { if (view != 0) onOpenDay(d) }, textAlign = TextAlign.Center, fontSize = 12.sp,
                    color = if (d == today) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                )
            }
        }
        // ----- time grid -----
        Row(Modifier.weight(1f).verticalScroll(vScroll)) {
            Column(Modifier.width(GUTTER)) {
                for (h in firstHour until lastHour) {
                    Box(Modifier.height(hourH)) {
                        Text("${if (h % 12 == 0) 12 else h % 12}${if (h < 12) "a" else "p"}", fontSize = 10.sp,
                            modifier = Modifier.padding(start = 4.dp))
                    }
                }
            }
            for (date2 in days) {
                BoxWithConstraints(
                    Modifier.weight(1f).height(hourH * (lastHour - firstHour))
                        .drawBehind {
                            repeat(lastHour - firstHour) {
                                val y = hourH.toPx() * it
                                drawLine(Color.Gray.copy(alpha = 0.25f), Offset(0f, y), Offset(size.width, y))
                            }
                        }
                ) {
                    layoutDay(occ.filter { it.date == date2 }).forEach { (o, col, cols) ->
                        val mins = o.startTime.hour * 60 + o.startTime.minute - firstHour * 60
                        val dur = Duration.between(o.startTime, o.endTime).toMinutes()
                        val h = (hourH * (dur / 60f)).coerceAtLeast(18.dp)
                        val w = maxWidth / cols
                        ClassBlock(
                            o, Color(colorOf[o.courseId] ?: 0xFF888888.toInt()), w, textScale,
                            Modifier.offset(x = maxWidth * col / cols, y = hourH * (mins / 60f))
                                .width(w).height(h).padding(0.5.dp).clickable { onSelect(o) }
                        )
                    }
                    if (date2 == today) {   // Apple-style red line for the current time
                        val y = hourH * ((now.hour * 60 + now.minute - firstHour * 60) / 60f)
                        if (now.hour >= firstHour && now.hour < lastHour) {
                            Box(Modifier.offset(y = y).fillMaxWidth().height(2.dp).background(Color.Red))
                            Box(Modifier.offset(x = (-3).dp, y = y - 3.dp).size(8.dp).clip(CircleShape).background(Color.Red))
                        }
                    }
                }
            }
        }
    }
}

// ---------- the class block ----------

private class Info(val emoji: String, val label: String, val short: String, val section: String, val custom: String)

/** Works out the type (Lecture / Lab / Tutorial / Midterm...), the section, and any custom name from a class. */
private fun describe(o: Occurrence): Info {
    val (emoji, names) = when {
        o.kind == EventKind.MIDTERM -> "📝" to ("Midterm" to "Mid")
        o.kind == EventKind.QUIZ -> "📝" to ("Quiz" to "Quiz")
        o.kind == EventKind.EXTRA_LAB -> "🧪" to ("Extra lab" to "Lab+")
        o.kind == EventKind.OTHER -> "⭐" to ("Other" to "Misc")
        o.component == Component.LECTURE -> "📖" to ("Lecture" to "Lec")
        o.component == Component.LABORATORY -> "🧪" to ("Lab" to "Lab")
        o.component == Component.TUTORIAL -> "✏️" to ("Tutorial" to "Tut")
        else -> "⭐" to ("Other" to "Misc")
    }
    val rest = o.title.substringAfter(" - ", "")
    val section = Regex("""\b[A-Z]\d{2}\b""").find(rest)?.value ?: ""
    var custom = rest
    if (section.isNotEmpty()) custom = custom.replace(section, "")
    for (w in listOf("Laboratory", "Lecture", "Tutorial", "Lab", names.first)) custom = custom.replace(w, "", ignoreCase = true)
    return Info(emoji, names.first, names.second, section, custom.replace(Regex("\\s+"), " ").trim())
}

/** Status symbol: attended, missed, caught up, unconfirmed, cancelled. (Upcoming classes show none.) */
@Composable
private fun StatusMark(st: AttendanceStatus, caughtUp: Boolean, ignored: Boolean, ts: Float) {
    val sym = when (st) {
        AttendanceStatus.ATTENDED -> "✅"
        AttendanceStatus.MISSED -> if (caughtUp) "☑️" else "❌"
        AttendanceStatus.REVIEW -> if (caughtUp) "☑️" else "🔁"
        AttendanceStatus.UNCONFIRMED -> if (ignored) "🔕" else "❓"
        AttendanceStatus.CANCELLED -> "🚫"
        AttendanceStatus.UPCOMING -> return
    }
    Text(sym, fontSize = (11f * ts).sp, lineHeight = (13f * ts).sp, maxLines = 1, softWrap = false)
}

/**
 * Each piece (course code, status, type, section, room, name) is its own item in a flowing row:
 * if the next piece doesn't fit on the line, the WHOLE piece moves to the next line instead of being cut off.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ClassBlock(o: Occurrence, base: Color, w: Dp, ts: Float, modifier: Modifier) {
    val info = remember(o.title, o.kind, o.component) { describe(o) }
    val code = o.title.substringBefore(" - ")
    val faded = o.status == AttendanceStatus.ATTENDED || o.status == AttendanceStatus.CANCELLED ||
            ((o.status == AttendanceStatus.MISSED || o.status == AttendanceStatus.REVIEW) && o.caughtUp)
    val alpha = when {
        o.status == AttendanceStatus.CANCELLED -> 0.06f
        faded -> 0.14f
        else -> 0.35f
    }
    val darkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val textBase = if (darkTheme) base else lerp(base, Color.Black, 0.5f)   // darker text on the light theme
    val fg = if (faded) textBase.copy(alpha = 0.75f) else textBase
    val shape = RoundedCornerShape(5.dp)
    val wide = w >= 80.dp

    Box(
        modifier.clip(shape).background(base.copy(alpha = alpha))
            .then(if (o.status == AttendanceStatus.MISSED && !o.caughtUp) Modifier.border(2.dp, Color.Red, shape)
            else if (o.status == AttendanceStatus.REVIEW && !o.caughtUp) Modifier.border(2.dp, Color(0xFFFF9F0A), shape) else Modifier)
    ) {
        FlowRow(
            Modifier.padding(horizontal = 4.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(code, color = fg, fontSize = ((if (wide) 13f else 10f) * ts).sp, lineHeight = ((if (wide) 15f else 11f) * ts).sp,
                fontWeight = FontWeight.Bold)
            StatusMark(o.status, o.caughtUp, o.ignored, ts)
            Text(
                if (wide) "${info.emoji} ${info.label.uppercase()}" else "${info.emoji} ${info.short}",
                color = Color.White, fontSize = ((if (wide) 10f else 9f) * ts).sp, fontWeight = FontWeight.Bold,
                maxLines = 1, softWrap = false,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.35f))
                    .padding(horizontal = 5.dp, vertical = 1.dp)
            )
            if (info.section.isNotEmpty()) Text(info.section, color = fg, fontSize = (9f * ts).sp, lineHeight = (11f * ts).sp, maxLines = 1, softWrap = false)
            if (o.room.isNotBlank()) Text(o.room, color = fg, fontSize = (9f * ts).sp, lineHeight = (11f * ts).sp)
            if (info.custom.isNotEmpty()) Text(info.custom, color = fg, fontSize = (9f * ts).sp, lineHeight = (11f * ts).sp)
        }
    }
}

// ---------- overlapping classes: split the width like Apple Calendar ----------

private data class Placed(val o: Occurrence, val col: Int, val cols: Int)

/** Groups classes that overlap in time and gives each one a column inside its group. */
private fun layoutDay(list: List<Occurrence>): List<Placed> {
    val sorted = list.sortedWith(compareBy({ it.startTime }, { it.endTime }))
    val clusters = mutableListOf<MutableList<Occurrence>>()
    var end: LocalTime? = null
    for (o in sorted) {
        val e = end
        if (e == null || !o.startTime.isBefore(e)) {
            clusters += mutableListOf(o); end = o.endTime
        } else {
            clusters.last() += o
            if (o.endTime.isAfter(e)) end = o.endTime
        }
    }
    val out = mutableListOf<Placed>()
    for (cl in clusters) {
        val colEnds = mutableListOf<LocalTime>()
        val assigned = cl.map { o ->
            var c = colEnds.indexOfFirst { !it.isAfter(o.startTime) }
            if (c == -1) { colEnds += o.endTime; c = colEnds.size - 1 } else colEnds[c] = o.endTime
            o to c
        }
        assigned.forEach { (o, c) -> out += Placed(o, c, colEnds.size) }
    }
    return out
}

// ---------- month view ----------

/** 6 weeks of day cells; each class is a colored dot (faded = attended, red ring = missed). Tap a day to open it. */
@Composable
private fun MonthGrid(
    gridStart: LocalDate, month: java.time.Month, occ: List<Occurrence>, colorOf: Map<Long, Int>,
    today: LocalDate, onDay: (LocalDate) -> Unit, modifier: Modifier
) {
    val byDay = occ.filter { it.status != AttendanceStatus.CANCELLED }.groupBy { it.date }
    val text = MaterialTheme.colorScheme.onSurface
    Column(modifier) {
        Row(Modifier.fillMaxWidth()) {
            for (i in 0..6) {
                Text(DayOfWeek.of((weekFirst.value - 1 + i) % 7 + 1).getDisplayName(TextStyle.NARROW, Locale.ENGLISH),
                    Modifier.weight(1f), textAlign = TextAlign.Center, fontSize = 12.sp)
            }
        }
        for (r in 0..5) {
            Row(Modifier.weight(1f).fillMaxWidth()) {
                for (c in 0..6) {
                    val d = gridStart.plusDays((r * 7 + c).toLong())
                    Column(
                        Modifier.weight(1f).fillMaxHeight()
                            .border(0.5.dp, Color.Gray.copy(alpha = 0.25f))
                            .clickable { onDay(d) }.padding(2.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            "${d.dayOfMonth}", fontSize = 12.sp,
                            color = when {
                                d == today -> MaterialTheme.colorScheme.primary
                                d.month == month -> text
                                else -> text.copy(alpha = 0.35f)
                            },
                            fontWeight = if (d == today) FontWeight.Bold else null
                        )
                        val list = (byDay[d] ?: emptyList()).sortedBy { it.startTime }
                        list.take(8).chunked(4).forEach { rowItems ->
                            Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                rowItems.forEach { o ->
                                    val base = Color(colorOf[o.courseId] ?: 0xFF888888.toInt())
                                    val faded = o.status == AttendanceStatus.ATTENDED ||
                                            ((o.status == AttendanceStatus.MISSED || o.status == AttendanceStatus.REVIEW) && o.caughtUp)
                                    val missed = o.status == AttendanceStatus.MISSED && !o.caughtUp
                                    val review = o.status == AttendanceStatus.REVIEW && !o.caughtUp
                                    Box(
                                        Modifier.size(7.dp).clip(CircleShape)
                                            .background(base.copy(alpha = if (faded) 0.3f else 1f))
                                            .then(if (missed) Modifier.border(1.5.dp, Color.Red, CircleShape)
                                            else if (review) Modifier.border(1.5.dp, Color(0xFFFF9F0A), CircleShape) else Modifier)
                                    )
                                }
                            }
                        }
                        if (list.size > 8) Text("+${list.size - 8}", fontSize = 9.sp)
                    }
                }
            }
        }
    }
}