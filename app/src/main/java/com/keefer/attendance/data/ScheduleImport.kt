package com.keefer.attendance.data

import android.content.Context
import android.net.Uri
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.abs

// ---------- Parsed result (shown on a preview screen before saving) ----------

data class ParsedMeeting(
    val courseCode: String,      // "ELG 3136"
    val courseTitle: String,     // "ELECTRONICS II"
    val section: String,         // "A00"
    val component: Component,
    val day: DayOfWeek,
    val start: LocalTime,
    val end: LocalTime,
    val room: String             // best effort, may be partial/blank: edit later
)

data class ParsedSchedule(
    val termName: String,        // "Fall 2026"
    val termStart: LocalDate,
    val termEnd: LocalDate,
    val meetings: List<ParsedMeeting>
)

// ---------- 1. PDF -> text ----------

fun extractPdfText(context: Context, uri: Uri): String {
    PDFBoxResourceLoader.init(context)
    context.contentResolver.openInputStream(uri)!!.use { input ->
        PDDocument.load(input).use { doc ->
            val stripper = PDFTextStripper().apply { sortByPosition = true }
            return stripper.getText(doc)
        }
    }
}

// ---------- 2. text -> ParsedSchedule ----------

object ScheduleParser {
    private const val TM = """\d{1,2}:\d{2}\s?[AP]M"""
    private val courseRx = Regex("""^\s*([A-Z]{3,4} \d{4}) - (.+?)\s*$""")
    private val dayTimeRx = Regex("""\b(Mo|Tu|We|Th|Fr|Sa|Su)\s+($TM)""")
    private val timeRx = Regex(TM)
    private val endRx = Regex("""(\d{1,2}:\d{2})\s?([AP])""")
    private val roomNumRx = Regex("""^\s*([A-Z]\d{2,3})\b""")
    private val sectionRx = Regex("""\b([A-Z]\d{2})\s+(Lecture|Laboratory|Tutorial|Seminar|Discussion|Practicum|Lab)\b""")
    private val roomRx = Regex("""\(([A-Z]{2,5})\)\s*([A-Za-z]?\d+[A-Za-z]?|AUD)?""")
    private val termRx = Regex("""(\d{4}) (Fall|Winter|Summer) Term""")
    private val dateRx = Regex("""\d{2}/\d{2}/\d{4}(?!,)""")   // (?!,) skips the page-header timestamp

    private val timeFmt = DateTimeFormatter.ofPattern("h:mma", Locale.ENGLISH)
    private val dateFmt = DateTimeFormatter.ofPattern("dd/MM/yyyy")   // uOttawa uses DD/MM/YYYY
    private val days = mapOf(
        "Mo" to DayOfWeek.MONDAY, "Tu" to DayOfWeek.TUESDAY, "We" to DayOfWeek.WEDNESDAY,
        "Th" to DayOfWeek.THURSDAY, "Fr" to DayOfWeek.FRIDAY, "Sa" to DayOfWeek.SATURDAY,
        "Su" to DayOfWeek.SUNDAY
    )

    private fun time(s: String) = LocalTime.parse(s.replace(" ", "").uppercase(), timeFmt)

    private class Raw(val line: Int, val day: DayOfWeek, val start: LocalTime, val end: LocalTime, val room: String)
    private class Draft(val code: String, val title: String) {
        val raws = mutableListOf<Raw>()
        val heads = mutableListOf<Triple<Int, String, String>>()   // line, section, component
    }

    fun parse(text: String): ParsedSchedule? {
        val term = termRx.find(text) ?: return null
        val dates = dateRx.findAll(text).map { it.value }.toList()
        if (dates.size < 2) return null
        val lines = text.lines()

        // The PDF is a table whose cells get interleaved, so we work line by line:
        // a line with "Tu 5:30PM" starts a meeting; the end time can be on the next line.
        val drafts = mutableListOf<Draft>()
        lines.forEachIndexed { i, line ->
            courseRx.find(line)?.let { drafts += Draft(it.groupValues[1], it.groupValues[2]); return@forEachIndexed }
            val d = drafts.lastOrNull() ?: return@forEachIndexed
            dayTimeRx.find(line)?.let { m ->
                val rest = line.substring(m.range.last + 1) + "\n" + lines.drop(i + 1).take(3).joinToString("\n")
                val end = endRx.find(rest) ?: return@let
                val window = lines.subList(i, minOf(i + 2, lines.size)).joinToString("\n")
                val rm = roomRx.find(window)
                var room = rm?.groupValues?.drop(1)?.filter { it.isNotBlank() }?.joinToString(" ") ?: ""
                if (rm != null && rm.groupValues[2].isBlank()) {
                    val num = lines.drop(i + 1).take(3).firstNotNullOfOrNull { roomNumRx.find(it)?.groupValues?.get(1) }
                    if (num != null) room += " $num"
                }
                d.raws += Raw(i, days.getValue(m.groupValues[1]), time(m.groupValues[2]), time(end.groupValues[1] + end.groupValues[2] + "M"), room)
            }
            sectionRx.find(line)?.let { d.heads += Triple(i, it.groupValues[1], it.groupValues[2]) }
        }

        // Each section header (e.g. "A01 Laboratory") belongs to the nearest meeting line;
        // meetings with no header of their own (e.g. a lecture's 2nd weekday) inherit the previous one.
        val out = mutableListOf<ParsedMeeting>()
        for (d in drafts) {
            if (d.raws.isEmpty()) continue
            val starts = mutableMapOf<Int, Pair<String, String>>()
            for ((line, sec, comp) in d.heads) {
                val k = d.raws.indices.minWithOrNull(compareBy({ abs(d.raws[it].line - line) }, { d.raws[it].line }))!!
                starts[k] = sec to comp
            }
            var cur = "" to "Other"
            d.raws.forEachIndexed { k, r ->
                cur = starts[k] ?: cur
                out += ParsedMeeting(d.code, d.title, cur.first, componentOf(cur.second), r.day, r.start, r.end, r.room)
            }
        }
        if (out.isEmpty()) return null
        val start = LocalDate.parse(dates[0], dateFmt)
        var end = LocalDate.parse(dates[1], dateFmt)
        if (end.isBefore(start.plusDays(30))) {          // PDF prints the end as MM/DD
            val (m, d, y) = dates[1].split("/")
            end = LocalDate.of(y.toInt(), m.toInt(), d.toInt())
        }
        return ParsedSchedule("${term.groupValues[2]} ${term.groupValues[1]}", start, end, out)
    }

    private fun componentOf(s: String) = when (s) {
        "Lecture" -> Component.LECTURE
        "Laboratory", "Lab" -> Component.LABORATORY
        "Tutorial" -> Component.TUTORIAL
        else -> Component.OTHER
    }
}

// ---------- 3. ParsedSchedule -> database ----------

private val palette = listOf(
    0xFFFF9F0A, 0xFF0A84FF, 0xFFFF453A, 0xFF30D158,
    0xFFBF5AF2, 0xFF64D2FF, 0xFFFFD60A, 0xFFFF375F
).map { it.toInt() }

/** One Occurrence per week between the meeting's start and end date. */
fun generateOccurrences(m: Meeting, c: Course, now: LocalDateTime, pastStatus: AttendanceStatus): List<Occurrence> {
    val label = m.component.name.lowercase().replaceFirstChar { it.uppercase() }
    val out = mutableListOf<Occurrence>()
    var d = m.startDate.with(TemporalAdjusters.nextOrSame(m.dayOfWeek))
    while (!d.isAfter(m.endDate)) {
        val over = LocalDateTime.of(d, m.endTime).isBefore(now)
        out += Occurrence(
            courseId = c.id, meetingId = m.id, component = m.component,
            title = "${c.code} - ${m.section} $label",
            date = d, startTime = m.startTime, endTime = m.endTime, room = m.room,
            status = if (over) pastStatus else AttendanceStatus.UPCOMING
        )
        d = d.plusWeeks(1)
    }
    return out
}

/** Saves a confirmed schedule. Returns the new term's id. */
suspend fun importSchedule(
    dao: AttendanceDao,
    s: ParsedSchedule,
    now: LocalDateTime = LocalDateTime.now(),
    pastStatus: AttendanceStatus = AttendanceStatus.UNCONFIRMED   // what classes that already happened start as
): Long {
    val termId = dao.insertTerm(Term(name = s.termName, startDate = s.termStart, endDate = s.termEnd))
    s.meetings.groupBy { it.courseCode }.entries.forEachIndexed { idx, (code, list) ->
        val course = Course(
            termId = termId, code = code, title = list.first().courseTitle,
            colorArgb = palette[idx % palette.size]
        ).let { it.copy(id = dao.insertCourse(it)) }
        for (p in list) {
            val meeting = Meeting(
                courseId = course.id, component = p.component, section = p.section,
                dayOfWeek = p.day, startTime = p.start, endTime = p.end, room = p.room,
                instructor = "", startDate = s.termStart, endDate = s.termEnd
            ).let { it.copy(id = dao.insertMeeting(it)) }
            dao.insertOccurrences(generateOccurrences(meeting, course, now, pastStatus))
        }
    }
    return termId
}
