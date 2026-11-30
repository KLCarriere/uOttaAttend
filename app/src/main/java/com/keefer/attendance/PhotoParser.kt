package com.keefer.attendance

import com.keefer.attendance.data.Component
import com.keefer.attendance.data.ScheduleParser
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.abs
import kotlin.math.roundToInt

/** One line of text the OCR found, with where it sits in the picture (pixels). */
data class OcrLine(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val cx get() = (left + right) / 2
    val cy get() = (top + bottom) / 2
    val h get() = (bottom - top).coerceAtLeast(1)
}

/** A guessed weekly class. The review screen lets you fix anything that's wrong. */
data class DraftMeeting(
    val code: String, val title: String, val section: String, val component: Component,
    val day: DayOfWeek, val start: LocalTime, val end: LocalTime, val room: String,
    val guessed: Boolean = false      // true = the times were estimated from where the block sits in the picture
)

data class PhotoDraft(val termName: String, val start: LocalDate, val end: LocalDate, val meetings: List<DraftMeeting>, val layout: String)

/**
 * Turns OCR text into a draft schedule. A photo has no fixed format, so this tries two layouts:
 *  - a LIST (course heading, then rows with days + times), and
 *  - a weekly GRID (day names across the top, hours down the side, class blocks in between).
 * It then keeps whichever found more classes. It never has to be right: you review everything before saving.
 */
object PhotoParser {
    private val codeRx = Regex("""\b([A-Z]{3,4})\s?(\d{4}[A-Z]?)\b""")
    private val headingRx = Regex("""^\s*([A-Z]{3,4})\s?(\d{4}[A-Z]?)\b""")
    private val sectionRx = Regex("""\b([A-Z]\d{2})\b""")
    private val roomRx = Regex("""\b([A-Z]{2,5})\s?([A-Z]?\d{2,4}[A-Z]?)\b""")
    private const val CW = """(?:[Ll]ecture|LEC|[Ll]aboratory|LAB|[Tt]utorial|TUT|DGD|[Dd]iscussion)"""
    // OCR often reads A00 as "AOO" or A01 as "AOL"; accept that only right next to a class-type word
    private val sectionAfterRx = Regex("""\b([A-Z][0-9OIL]{2})\b[-\s]*$CW\b""")
    private val sectionBeforeRx = Regex("""$CW[-\s]*\b([A-Z][0-9OIL]{2})\b""")
    private val timeRangeRx = Regex("""(?i)\b(\d{1,2})(?::(\d{2}))?\s*([ap])?\.?(?:m\.?)?\s*(?:-|to|until)\s*(\d{1,2})(?::(\d{2}))?\s*([ap])?\.?(?:m\.?)?""")
    private val dayLongRx = Regex("""(?i)\b(mon(?:day)?|tue(?:s|sday)?|wed(?:nesday)?|thu(?:r|rs|rsday)?|fri(?:day)?|sat(?:urday)?|sun(?:day)?)\b""")
    private val dayShortRx = Regex("""\b((?:Mo|Tu|We|Th|Fr|Sa|Su)+)\b""")
    private val headerDayRx = Regex("""(?i)^(mon|tue|wed|thu|fri|sat|sun)[a-z]*\.?(?:\s*,?\s*\d{1,2})?$""")
    private val headerShortRx = Regex("""^(Mo|Tu|We|Th|Fr|Sa|Su)\.?(?:\s*\d{1,2})?$""")
    private val axisRx = Regex("""(?i)^(\d{1,2})(?::(\d{2}))?\s?([ap])?\.?(?:m\.?)?$""")
    private val lecRx = Regex("""(?i)\b(lecture|lec)\b""")
    private val labRx = Regex("""(?i)\b(laboratory|lab)\b""")
    private val tutRx = Regex("""(?i)\b(tutorial|tut|dgd|discussion)\b""")
    private val seasonRx = Regex("""(?i)\b(fall|winter|summer)\b\s*(?:term\s*)?(\d{4})|(\d{4})\s*(fall|winter|summer)""")

    private fun norm(s: String) = s.replace('–', '-').replace('—', '-').replace('−', '-').replace('~', '-').replace('：', ':').replace(' ', ' ').trim()

    private fun dayOf(token: String): DayOfWeek? = when (token.take(2).lowercase()) {
        "mo" -> DayOfWeek.MONDAY; "tu" -> DayOfWeek.TUESDAY; "we" -> DayOfWeek.WEDNESDAY; "th" -> DayOfWeek.THURSDAY
        "fr", "er" -> DayOfWeek.FRIDAY; "sa" -> DayOfWeek.SATURDAY; "su" -> DayOfWeek.SUNDAY; else -> null
    }

    /** The weekdays named in `text`, in order, without repeats ("MoWe", "Mon, Wed", "Tuesday"). */
    private fun daysIn(text: String): List<DayOfWeek> {
        val found = mutableListOf<Pair<Int, DayOfWeek>>()
        for (m in dayLongRx.findAll(text)) dayOf(m.value)?.let { found.add(m.range.first to it) }
        for (m in dayShortRx.findAll(text)) {
            m.value.chunked(2).forEachIndexed { i, t -> dayOf(t)?.let { found.add(m.range.first + i * 2 to it) } }
        }
        return found.sortedBy { it.first }.map { it.second }.distinct()
    }

    private fun parseRange(m: MatchResult): Pair<LocalTime, LocalTime>? {
        val g = m.groupValues
        val h1 = g[1].toInt(); val m1 = g[2].toIntOrNull() ?: 0
        val h2 = g[4].toInt(); val m2 = g[5].toIntOrNull() ?: 0
        val ap1 = g[3].lowercase(); val ap2 = g[6].lowercase()
        if (h1 > 23 || h2 > 23 || m1 > 59 || m2 > 59) return null
        fun to24(h: Int, ap: String) = when { ap == "p" && h < 12 -> h + 12; ap == "a" && h == 12 -> 0; else -> h }
        var s: Int; var e: Int
        if (ap1.isEmpty() && ap2.isEmpty()) {
            s = h1; e = h2
            if (h1 <= 12 && h2 <= 12) {                  // no AM/PM printed: classes run roughly 7am-10pm
                if (h1 < 7) s += 12
                if (e < 7) e += 12
                if (e * 60 + m2 <= s * 60 + m1 && e < 12) e += 12
            }
        } else {
            e = to24(h2, ap2.ifEmpty { ap1 })
            s = to24(h1, ap1.ifEmpty { ap2 })
            if (ap1.isEmpty() && s * 60 + m1 >= e * 60 + m2 && s >= 12) s -= 12   // "11:30-1pm"
        }
        if (s > 23 || e > 23) return null
        val a = LocalTime.of(s, m1); val b = LocalTime.of(e, m2)
        return if (b.isAfter(a)) a to b else null
    }

    private fun compOf(t: String): Component? = when {
        lecRx.containsMatchIn(t) -> Component.LECTURE
        labRx.containsMatchIn(t) -> Component.LABORATORY
        tutRx.containsMatchIn(t) -> Component.TUTORIAL
        else -> null
    }

    private fun courseCode(m: MatchResult) = "${m.groupValues[1]} ${m.groupValues[2]}"

    private fun findSection(t: String): String {
        sectionRx.find(t)?.let { return it.groupValues[1] }
        val m = sectionAfterRx.find(t) ?: sectionBeforeRx.find(t) ?: return ""
        val x = m.groupValues[1]
        return x.take(1) + x.drop(1).replace('O', '0').replace('I', '1').replace('L', '1')
    }

    /** Section, type and room from a snippet of text that describes one class. `courseText` = the course code to ignore (it looks like a room). */
    private fun details(snippet: String, courseText: String = ""): Triple<String, Component?, String> {
        var t = snippet
        timeRangeRx.findAll(t).toList().reversed().forEach { t = t.removeRange(it.range) }
        if (courseText.isNotEmpty()) t = t.replaceFirst(courseText, " ")
        val comp = compOf(t)
        val section = findSection(t)
        var rest = t
        rest = sectionRx.replace(rest, " "); rest = sectionAfterRx.replace(rest, " "); rest = sectionBeforeRx.replace(rest, " "); rest = lecRx.replace(rest, " "); rest = labRx.replace(rest, " "); rest = tutRx.replace(rest, " ")
        rest = dayLongRx.replace(rest, " "); rest = dayShortRx.replace(rest, " ")
        val room = roomRx.find(rest)?.let { "${it.groupValues[1]} ${it.groupValues[2]}" } ?: ""
        return Triple(section, comp, room)
    }

    // ---------- list layout ----------

    /** Lines that sit at the same height become one row of text, left to right. */
    fun rowsOf(lines: List<OcrLine>): List<String> {
        if (lines.isEmpty()) return emptyList()
        val sorted = lines.sortedBy { it.cy }
        val med = lines.map { it.h }.sorted()[lines.size / 2]
        val rows = mutableListOf<MutableList<OcrLine>>()
        for (l in sorted) {
            val row = rows.lastOrNull()
            if (row != null && abs(l.cy - row.map { it.cy }.average()) < med * 0.6) row.add(l) else rows.add(mutableListOf(l))
        }
        return rows.map { r -> r.sortedBy { it.left }.joinToString(" ") { it.text } }
    }

    private fun parseRows(rows: List<String>): List<DraftMeeting> {
        val out = mutableListOf<DraftMeeting>()
        var code = ""; var title = ""
        var lastSection = ""; var lastComp: Component? = null
        rows.forEachIndexed { i, row ->
            val ranges = timeRangeRx.findAll(row).toList()
            val timed = ranges.filter { daysIn(row.substring(maxOf(0, it.range.first - 24), it.range.first)).isNotEmpty() }
            // A course heading starts the row. (A code in the middle of a row is usually a room like "FSS 1030".)
            val heading = if (timed.isEmpty()) headingRx.find(row) else null
            (heading ?: if (code.isEmpty()) codeRx.find(row) else null)?.let { cm ->
                val c = courseCode(cm)
                if (c != code) { code = c; lastSection = ""; lastComp = null }
                if (timed.isEmpty()) {
                    title = row.substring(cm.range.last + 1).trim().trimStart('-', ':', ' ').trim().take(80)
                } else title = ""
            }
            for (tr in timed) {
                val range = parseRange(tr) ?: continue
                val days = daysIn(row.substring(maxOf(0, tr.range.first - 24), tr.range.first))
                val prev = rows.getOrNull(i - 1)?.takeIf { timeRangeRx.find(it) == null } ?: ""
                val next = rows.getOrNull(i + 1)?.takeIf { timeRangeRx.find(it) == null } ?: ""
                var (sec, comp, room) = details(row)
                if (sec.isEmpty() && comp == null) { val d = details("$prev $next"); sec = d.first; comp = d.second; if (room.isEmpty()) room = d.third }
                if (sec.isNotEmpty() || comp != null) { lastSection = sec.ifEmpty { lastSection }; lastComp = comp ?: lastComp }
                for (d in days) out.add(DraftMeeting(code, title, sec.ifEmpty { lastSection }, comp ?: lastComp ?: Component.OTHER, d, range.first, range.second, room))
            }
        }
        return out
    }

    // ---------- weekly grid layout ----------

    private val headerLooseRx = Regex("""(?i)^(mon|tue|wed|thu|fri|sat|sun)[a-z]{0,6}\.?[\s\d,]{0,3}(?:w\d+)?$""")
    private val codeDashSecRx = Regex("""\b([A-Z]{3,4})\s?(\d{4}[A-Z]?)\s*-\s*([A-Z][0-9OIL]{2})\b""")
    private val digitO1 = Regex("""(?<=\d)O""")
    private val digitO2 = Regex("""\bO(?=\d)""")
    private val roomLead = Regex("""^[^A-Za-z0-9]*(?:O\s+)?""")
    private val roomOFix = Regex("""\b([A-Z])O(\d)\b""")
    private val typeStart = Regex("""^(?:$CW)\b""")
    /** "O 4-5:2OPM" -> " 4-5:20PM": the clock icon reads as O and zeros read as O. */
    private fun normT(t: String) = t.replace(digitO1, "0").replace(digitO2, " ")
    /** Room of a calendar block = its leftover text lines (not the code, type or time line). */
    private fun gridRoom(b: List<OcrLine>, code: String): String {
        val out = mutableListOf<String>()
        for (r in rowsOf(b)) {
            if (timeRangeRx.containsMatchIn(normT(r)) || r.contains(code)) continue
            val t = r.replace(roomLead, "").trim(' ', '.', '…')
            if (t.isEmpty() || typeStart.containsMatchIn(t) || t.all { it.isDigit() }) continue
            out.add(t)
        }
        return out.joinToString(" ").replace(roomOFix, "$1" + "0" + "$2")
    }

    private fun parseGrid(lines: List<OcrLine>): List<DraftMeeting>? {
        if (lines.size < 6) return null
        val med = lines.map { it.h }.sorted()[lines.size / 2]
        val cands = lines.mapNotNull { l ->
            val t = l.text.trim()
            val d = if (t.length <= 14 && headerLooseRx.matches(t.replace(" ", ""))) dayOf(t) else null
            d?.let { l to it }
        }
        if (cands.size < 3) return null
        // the biggest set of different weekday names sitting on the same row is the header
        val header = cands.map { (a, _) -> cands.filter { abs(it.first.cy - a.cy) < med * 1.5 }.distinctBy { it.second } }.maxByOrNull { it.size } ?: return null
        if (header.size < 3) return null
        val cols = header.map { it.second to it.first.cx }.sortedBy { it.second }
        val headerCy = header.map { it.first.cy }.average()
        val colW = cols.zipWithNext { a, b -> b.second - a.second }.sorted().let { it[it.size / 2] }.coerceAtLeast(1)
        val headerSet = header.map { it.first }.toSet()
        // column edges: halfway between header centres; the outer columns extend half a column
        val edges = listOf(cols.first().second - colW / 2) + cols.zipWithNext { a, b -> (a.second + b.second) / 2 } + listOf(cols.last().second + colW / 2)
        fun colOf(x: Int): Int? = (0 until cols.size).firstOrNull { x >= edges[it] && x < edges[it + 1] }

        // hour labels down the left give pixels -> minutes; only needed when a block shows no printed time
        val axis = lines.filter { it !in headerSet && it.cx < edges[0] && it.cy > headerCy && axisRx.matches(it.text.trim()) }.sortedBy { it.cy }
        var prev = -1
        val pts = mutableListOf<Pair<Int, Int>>()
        for (l in axis) {
            val m = axisRx.matchEntire(l.text.trim()) ?: continue
            val h = m.groupValues[1].toInt(); val mi = m.groupValues[2].toIntOrNull() ?: 0; val ap = m.groupValues[3].lowercase()
            if (h > 23 || mi > 59) continue
            val hh = when {
                ap == "p" -> if (h < 12) h + 12 else h
                ap == "a" -> if (h == 12) 0 else h
                prev < 0 -> if (h in 1..6) h + 12 else h
                else -> listOfNotNull(h, if (h in 1..11) h + 12 else null).firstOrNull { it * 60 + mi > prev } ?: h
            }
            val mins = hh * 60 + mi
            if (mins <= prev) continue
            prev = mins; pts.add(l.cy to mins)
        }
        var minutesAt: ((Int) -> Int)? = null
        if (pts.size >= 2 && pts.last().first > pts.first().first) {
            val slope = (pts.last().second - pts.first().second).toDouble() / (pts.last().first - pts.first().first)
            if (slope > 0) minutesAt = { y -> (((pts.first().second + slope * (y - pts.first().first)) / 5.0).roundToInt() * 5).coerceIn(0, 24 * 60 - 5) }
        }

        val axisSet = axis.toSet()
        val body = lines.filter { it !in headerSet && it !in axisSet && it.cy > headerCy + med / 2 && colOf(it.left + 5) != null }
        val out = mutableListOf<DraftMeeting>()
        for (ci in cols.indices) {
            val mine = body.filter { colOf(it.left + 5) == ci }.sortedWith(compareBy({ it.top }, { it.left }))
            val blocks = mutableListOf<MutableList<OcrLine>>()
            for (l in mine) {
                val b = blocks.lastOrNull()
                // a block ends with its printed time line; a big vertical gap also starts a new block
                val startsNew = b == null || b.any { timeRangeRx.containsMatchIn(it.text) } || l.top - b.last().bottom > l.h * 1.2
                if (startsNew) blocks.add(mutableListOf(l)) else b!!.add(l)
            }
            for (b in blocks) {
                val text = normT(rowsOf(b).joinToString(" "))
                val dm = codeDashSecRx.find(text)
                val cm = dm ?: codeRx.find(text) ?: continue
                val code = courseCode(cm)
                val explicit = timeRangeRx.findAll(text).firstNotNullOfOrNull { parseRange(it) }
                // Without a printed time range the picture only shows where a block STARTS, so snap that to :00/:30
                // and assume a typical length (these get a warning in the review screen).
                val at = minutesAt
                val (s, e) = explicit ?: run {
                    if (at == null) return@run null
                    val a = (at(b.first().top) / 30.0).roundToInt() * 30
                    val z = a + if (compOf(text) == Component.LABORATORY) 170 else 80
                    if (z >= 24 * 60) return@run null
                    LocalTime.of(a / 60, a % 60) to LocalTime.of(z / 60, z % 60)
                } ?: continue
                val sec = dm?.groupValues?.get(3)?.let { it.take(1) + it.drop(1).replace('O', '0').replace('I', '1').replace('L', '1') }
                    ?: findSection(text)
                out.add(DraftMeeting(code, "", sec, compOf(text) ?: Component.OTHER, cols[ci].first, s, e, gridRoom(b, code), guessed = explicit == null))
            }
        }
        return out.takeIf { it.isNotEmpty() }
    }

    // ---------- Student Center style table ----------
    // Columns: Section | Component | Days & Times | Room | Instructor | Dates. Cells that wrap onto two lines
    // (a time range, "161 Louis / Pasteur (CBY) / C03") are put back together by position.

    private val tblHeadRx = Regex("""^\s*([A-Z]{3,4})\s?(\d{4}[A-Z]?)\s*-?\s*(.*)$""")
    private val dayTimeRx = Regex("""\b((?:Mo|Tu|We|Th|Fr|Er|Sa|Su)+)\b\s*(\d{1,2}:\d{2}\s?[AaPp][Mm]?)""")
    private val timeTokRx = Regex("""\d{1,2}:\d{2}\s?[AaPp][Mm]?""")
    private val secTokRx = Regex("""\b([A-Z][0-9OIL]{2})\b""")
    private val secFullRx = Regex("""[A-Z][0-9OIL]{2}""")
    private val numRx = Regex("""[A-Z]?[0-9O]{2,4}[A-Z]?|AUD""")
    private val bldRx = Regex("""\(([A-Z]{2,5})\)\s*([A-Z]?[0-9O]{2,4}[A-Z]?|AUD)?""")
    private val tailNumRx = Regex("""\)\s*([A-Z]?[0-9O]{2,4}[A-Z]?)$""")
    private val dateTokRx = Regex("""\d{2}/\d{2}/\d{4}""")
    private val t12Rx = Regex("""(\d{1,2}):(\d{2})\s?([AaPp])""")
    private val upperWordRx = Regex("""[A-Z]{3}""")

    private fun t12(s: String): LocalTime? {
        val m = t12Rx.find(s) ?: return null
        var h = m.groupValues[1].toInt(); val mi = m.groupValues[2].toInt(); val p = m.groupValues[3].lowercase()
        if (h < 1 || h > 12 || mi > 59) return null
        if (p == "p" && h < 12) h += 12
        if (p == "a" && h == 12) h = 0
        return LocalTime.of(h, mi)
    }

    private fun fixNum(t: String) = if (t.any { it.isDigit() }) t.take(1) + t.drop(1).replace('O', '0') else t

    private class Anchor(val line: OcrLine, val days: List<DayOfWeek>, val start: LocalTime, val end: LocalTime)

    private fun parseTable(lines: List<OcrLine>, today: LocalDate): PhotoDraft? {
        if (lines.isEmpty()) return null
        val minL = lines.minOf { it.left }
        val width = lines.maxOf { it.right } - minL
        val heads = mutableListOf<Triple<OcrLine, String, String>>()
        for (l in lines) {
            val m = tblHeadRx.find(l.text) ?: continue
            val title = m.groupValues[3].trim(' ', '-')
            val code = "${m.groupValues[1]} ${m.groupValues[2]}"
            if (title.isNotEmpty() && title == title.uppercase() && upperWordRx.containsMatchIn(title)) heads.add(Triple(l, code, title))
            else if (title.isEmpty() && l.left <= minL + 0.05 * width) {
                val same = lines.filter { it !== l && abs(it.cy - l.cy) < l.h * 0.7 && it.left >= l.right - 5 && it.text == it.text.uppercase() }
                val t = same.sortedBy { it.left }.joinToString(" ") { it.text }.trim(' ', '-')
                if (t.length >= 3) heads.add(Triple(l, code, t))
            }
        }
        heads.sortBy { it.first.cy }
        if (heads.isEmpty()) return null

        val out = mutableListOf<DraftMeeting>()
        for ((hi, h) in heads.withIndex()) {
            val (hl, code, title) = h
            val y1 = heads.getOrNull(hi + 1)?.first?.cy ?: Int.MAX_VALUE
            val blk = lines.filter { it.cy > hl.cy && it.cy < y1 }

            val anchors = mutableListOf<Anchor>()
            for (l in blk) {
                val m = dayTimeRx.find(l.text) ?: continue
                val days = m.groupValues[1].chunked(2).mapNotNull { dayOf(it) }
                val start = t12(m.groupValues[2]) ?: continue
                var end: LocalTime? = timeTokRx.find(l.text.substring(m.range.last + 1))?.let { t12(it.value) }
                if (end == null) {
                    end = blk.filter { it !== l && timeTokRx.containsMatchIn(it.text) && it.left >= l.left - 60 && it.left <= l.left + 80 && it.cy - l.cy > 0 && it.cy - l.cy < l.h * 2.8 }
                        .minByOrNull { it.cy - l.cy }?.let { c -> timeTokRx.find(c.text)?.let { t12(it.value) } }
                }
                if (end != null && end.isAfter(start) && days.isNotEmpty()) anchors.add(Anchor(l, days, start, end))
            }
            anchors.sortBy { it.line.cy }
            if (anchors.isEmpty()) continue

            // section + type: a class-type word with a section token on its row
            val assign = mutableMapOf<Int, Pair<String, Component>>()
            for (c in blk) {
                val ct = dayTimeRx.find(c.text)?.let { c.text.substring(0, it.range.first) } ?: c.text
                val comp = compOf(ct) ?: continue
                if (ct.length > 40) continue
                var sec = secTokRx.find(ct)?.groupValues?.get(1) ?: ""
                if (sec.isEmpty()) {
                    sec = blk.filter { it !== c && abs(it.cy - c.cy) < c.h * 0.8 && it.right <= c.left + 5 && secFullRx.matches(it.text.trim()) }
                        .maxByOrNull { it.left }?.text?.trim() ?: ""
                }
                if (sec.isNotEmpty()) sec = sec.take(1) + sec.drop(1).replace('O', '0').replace('I', '1').replace('L', '1')
                val k = anchors.indices.minWithOrNull(compareBy({ abs(anchors[it].line.cy - c.cy) }, { anchors[it].line.cy }))!!
                assign[k] = sec to comp
            }

            var cur: Pair<String, Component?> = "" to null
            for ((k, a) in anchors.withIndex()) {
                assign[k]?.let { cur = it.first to it.second }
                val top = a.line.top - a.line.h * 0.5
                val bot = anchors.getOrNull(k + 1)?.let { it.line.top - a.line.h * 0.5 } ?: Double.MAX_VALUE
                val cell = listOf(a.line) + blk.filter { it !== a.line && it.cy >= top && it.cy < bot }.sortedWith(compareBy({ it.cy }, { it.left }))
                var room = ""
                for ((ci, c) in cell.withIndex()) {
                    val m = bldRx.find(c.text) ?: continue
                    var num = m.groupValues[2]
                    if (num.isEmpty()) {
                        num = cell.filter { it !== c && abs(it.cy - c.cy) < c.h * 2.5 && abs(it.cx - c.cx) < 250 }
                            .sortedBy { abs(it.cy - c.cy) }
                            .firstNotNullOfOrNull { n ->
                                val t = n.text.trim()
                                if (numRx.matches(t)) t else tailNumRx.find(t)?.groupValues?.get(1)
                            } ?: ""
                    }
                    room = "${m.groupValues[1]} ${fixNum(num)}".trim()
                    break
                }
                for (d in a.days) out.add(DraftMeeting(code, title, cur.first, cur.second ?: Component.OTHER, d, a.start, a.end, room))
            }
        }
        if (out.isEmpty()) return null

        // term dates: the Start/End column prints the same two dates on every row (DD/MM/YYYY; the end sometimes MM/DD)
        val dates = lines.sortedWith(compareBy({ it.top }, { it.left })).flatMap { dateTokRx.findAll(it.text).map { m -> m.value }.toList() }
        var start: LocalDate? = null; var end: LocalDate? = null
        if (dates.size >= 2) {
            fun d(s: String, dayFirst: Boolean): LocalDate? = runCatching {
                val (x, y, z) = s.split("/").map { it.toInt() }
                if (dayFirst) LocalDate.of(z, y, x) else LocalDate.of(z, x, y)
            }.getOrNull()
            start = d(dates[0], true)
            end = d(dates[1], true)
            val st = start
            if (st != null && (end == null || end.isBefore(st.plusDays(30)))) end = d(dates[1], false)
        }
        val name: String; val s0: LocalDate; val e0: LocalDate
        if (start != null && end != null && !end.isBefore(start)) {
            val season = when (start.monthValue) { in 9..12 -> "Fall"; in 1..4 -> "Winter"; else -> "Summer" }
            name = "$season ${start.year}"; s0 = start; e0 = end
        } else {
            val g = guessTerm(today); name = g.first; s0 = g.second.first; e0 = g.second.second
        }
        return PhotoDraft(name, s0, e0, out.distinct(), "Student Center table")
    }

    private fun guessTerm(today: LocalDate): Pair<String, Pair<LocalDate, LocalDate>> {
        val s = when (today.monthValue) { in 9..12 -> "Fall"; in 1..4 -> "Winter"; else -> "Summer" }
        return "$s ${today.year}" to seasonDates(s, today.year)
    }

    // ---------- putting it together ----------

    private fun seasonDates(season: String, year: Int): Pair<LocalDate, LocalDate> = when (season.lowercase()) {
        "fall" -> LocalDate.of(year, 9, 1) to LocalDate.of(year, 12, 20)
        "winter" -> LocalDate.of(year, 1, 1) to LocalDate.of(year, 4, 30)
        else -> LocalDate.of(year, 5, 1) to LocalDate.of(year, 8, 15)
    }

    fun parse(lines: List<OcrLine>, today: LocalDate = LocalDate.now()): PhotoDraft {
        val clean = lines.map { it.copy(text = norm(it.text)) }.filter { it.text.isNotBlank() }
        val rows = rowsOf(clean)

        // A Student Center / PDF-style table: read by position (best for that layout)
        runCatching { parseTable(clean, today) }.getOrNull()?.let { return it }

        // A screenshot of the same table as the PDF, with its term line? Then the PDF reader is exact.
        runCatching { ScheduleParser.parse(rows.joinToString("\n")) }.getOrNull()?.let { ps ->
            return PhotoDraft(ps.termName, ps.termStart, ps.termEnd, ps.meetings.map {
                DraftMeeting(it.courseCode, it.courseTitle, it.section, it.component, it.day, it.start, it.end, it.room)
            }, "uOttawa table")
        }

        val grid = runCatching { parseGrid(clean) }.getOrNull()
        val list = parseRows(rows)
        val (meetings, layout) = if (grid != null && grid.size >= list.size) grid to "weekly grid" else list to "list"

        val season = seasonRx.find(rows.joinToString(" "))
        val (name, dates) = if (season != null) {
            val s = season.groupValues[1].ifEmpty { season.groupValues[4] }
            val y = (season.groupValues[2].ifEmpty { season.groupValues[3] }).toInt()
            "${s.lowercase().replaceFirstChar { it.uppercase() }} $y" to seasonDates(s, y)
        } else {
            val g = guessTerm(today)
            g.first to g.second
        }
        return PhotoDraft(name, dates.first, dates.second, meetings.distinct(), layout)
    }
}