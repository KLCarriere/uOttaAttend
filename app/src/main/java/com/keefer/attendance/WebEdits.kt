package com.keefer.attendance

import android.content.Context
import androidx.room.withTransaction
import com.keefer.attendance.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * Edits made on the website are queued on the server. Before every upload the phone fetches the queue,
 * applies each edit to its own data (the phone stays the source of truth), then uploads the result.
 */
object WebEdits {
    /** How many edits the most recent pull found waiting on the server (applied or skipped). */
    @Volatile var lastFetched = 0

    /** Fetches and applies queued website edits. Returns how many were applied. Throws a readable error if the fetch fails. */
    suspend fun pull(ctx: Context): Int = withContext(Dispatchers.IO) {
        val token = Prefs.syncToken(ctx).trim()
        val base = Prefs.syncUrl(ctx).trim().trimEnd('/')
        val after = Prefs.appliedSeq(ctx)

        val conn = URL("$base/api/edits?after=$after").openConnection() as HttpURLConnection
        val text = try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("Authorization", "Bearer $token")
            when (val code = conn.responseCode) {
                200 -> conn.inputStream.bufferedReader().readText()
                401 -> error("wrong token (401)")
                else -> error("could not fetch web edits ($code)")
            }
        } finally { conn.disconnect() }

        val edits: JSONArray = try { JSONObject(text).getJSONArray("edits") } catch (e: Exception) { error("unexpected reply when fetching web edits") }
        lastFetched = edits.length()
        if (edits.length() == 0) return@withContext 0

        val db = AppDatabase.get(ctx)
        val dao = db.dao()
        val h = db.historyDao()
        val ids = loadIds(ctx)
        var applied = 0
        var maxSeq = after
        db.withTransaction {
            for (i in 0 until edits.length()) {
                val e = edits.getJSONObject(i)
                maxSeq = maxOf(maxSeq, e.getLong("seq"))
                // A bad or out-of-date edit (e.g. the class was deleted on the phone) is skipped, never fatal.
                if (runCatching { apply(dao, h, ids, e.getJSONObject("op")) }.getOrDefault(false)) applied++
            }
        }
        saveIds(ctx, ids)
        Prefs.setAppliedSeq(ctx, maxSeq)
        if (applied > 0) {
            History.clear()          // undo steps may refer to rows that just changed
            Scheduler.run(ctx)       // new or moved classes need their alarms; due ones become "to confirm"
        }
        applied
    }

    private fun loadIds(ctx: Context): MutableMap<Long, Long> {
        val o = runCatching { JSONObject(Prefs.idMap(ctx)) }.getOrDefault(JSONObject())
        return o.keys().asSequence().associate { it.toLong() to o.getLong(it) }.toMutableMap()
    }

    private fun saveIds(ctx: Context, ids: Map<Long, Long>) {
        val o = JSONObject()
        ids.entries.toList().takeLast(1000).forEach { o.put(it.key.toString(), it.value) }
        Prefs.setIdMap(ctx, o.toString())
    }

    private fun label(c: Component) = c.name.lowercase().replaceFirstChar { it.uppercase() }

    private suspend fun apply(dao: AttendanceDao, h: HistoryDao, ids: MutableMap<Long, Long>, op: JSONObject): Boolean {
        // A temporary (negative) id from the website means "the row an earlier edit created".
        fun rid(key: String): Long = op.getLong(key).let { if (it > 0) it else ids[it] ?: error("unknown temporary id") }
        fun remember(key: String, real: Long) { ids[op.getLong(key)] = real }

        when (op.getString("t")) {
            // ---------- single classes / events ----------
            "occ.set" -> {
                var o = dao.occurrence(rid("id")) ?: return false
                if (op.has("status")) o = o.copy(status = AttendanceStatus.valueOf(op.getString("status")), caughtUp = false, ignored = false)
                if (op.has("caughtUp")) o = o.copy(caughtUp = op.getBoolean("caughtUp"))
                if (op.has("ignored")) o = o.copy(ignored = op.getBoolean("ignored"))
                if (op.has("priority")) o = o.copy(priority = op.getInt("priority").coerceIn(0, 3))
                if (op.has("note")) o = o.copy(note = op.getString("note"))
                dao.update(o)
            }
            "occ.edit" -> {
                var o = dao.occurrence(rid("id")) ?: return false
                if (op.has("title")) o = o.copy(title = op.getString("title"))
                if (op.has("date")) o = o.copy(date = LocalDate.parse(op.getString("date")))
                if (op.has("start")) o = o.copy(startTime = LocalTime.parse(op.getString("start")))
                if (op.has("end")) o = o.copy(endTime = LocalTime.parse(op.getString("end")))
                if (op.has("room")) o = o.copy(room = op.getString("room"))
                require(o.endTime.isAfter(o.startTime))
                dao.update(o)
            }
            "occ.add" -> {
                val courseId = rid("courseId")
                if (dao.coursesNow().none { it.id == courseId }) return false
                val start = LocalTime.parse(op.getString("start")); val end = LocalTime.parse(op.getString("end"))
                require(end.isAfter(start))
                dao.insertOccurrences(listOf(Occurrence(
                    courseId = courseId, kind = EventKind.valueOf(op.getString("kind")),
                    component = Component.valueOf(op.getString("component")), title = op.getString("title"),
                    date = LocalDate.parse(op.getString("date")), startTime = start, endTime = end, room = op.getString("room")
                )))
                // the new row's id: the newest occurrence for that course/title/date (needed only if a later edit refers to it)
                h.occurrences().filter { it.courseId == courseId && it.title == op.getString("title") && it.date.toString() == op.getString("date") }
                    .maxByOrNull { it.id }?.let { remember("tmp", it.id) }
            }
            "occ.del" -> dao.deleteOccurrence(rid("id"))

            // ---------- courses and miss limits ----------
            "course.add" -> {
                val termId = rid("termId")
                if (dao.termsNow().none { it.id == termId }) return false
                val id = dao.insertCourse(Course(termId = termId, code = op.getString("code").trim().replace(" - ", "-"),
                    title = op.getString("title").trim(), colorArgb = op.getInt("color")))
                remember("tmp", id)
            }
            "course.edit" -> {
                val c = dao.coursesNow().firstOrNull { it.id == rid("id") } ?: return false
                val newCode = if (op.has("code")) op.getString("code").trim().replace(" - ", "-") else c.code
                val newTitle = if (op.has("title")) op.getString("title").trim() else c.title
                dao.updateCourse(c.id, newCode, newTitle)
                if (op.has("color") && op.getInt("color") != c.colorArgb) dao.setCourseColor(c.id, op.getInt("color"))
                if (newCode != c.code) dao.renameCourseInTitles(c.id, c.code, newCode)
            }
            "course.del" -> dao.deleteCourse(rid("id"))
            "limits.set" -> {
                val courseId = rid("courseId")
                if (dao.coursesNow().none { it.id == courseId }) return false
                val list = op.getJSONArray("limits")
                dao.deleteLimitsFor(courseId)
                for (i in 0 until list.length()) {
                    val l = list.getJSONObject(i)
                    dao.insertMissLimit(MissLimit(courseId = courseId, components = l.getString("components"), maxMisses = l.getInt("max")))
                }
            }

            // ---------- semesters ----------
            "term.add" -> {
                val s = LocalDate.parse(op.getString("start")); val e = LocalDate.parse(op.getString("end"))
                require(!e.isBefore(s))
                remember("tmp", dao.insertTerm(Term(name = op.getString("name").trim(), startDate = s, endDate = e)))
            }
            "term.edit" -> {
                val t = dao.termsNow().firstOrNull { it.id == rid("id") } ?: return false
                val s = if (op.has("start")) LocalDate.parse(op.getString("start")) else t.startDate
                val e = if (op.has("end")) LocalDate.parse(op.getString("end")) else t.endDate
                require(!e.isBefore(s))
                dao.updateTerm(t.id, if (op.has("name")) op.getString("name").trim() else t.name, s, e)
            }
            "term.del" -> dao.deleteTerm(rid("id"))

            // ---------- days off (same logic as the Days off screen) ----------
            "off.add" -> {
                val s = LocalDate.parse(op.getString("start")); val e = LocalDate.parse(op.getString("end"))
                require(!e.isBefore(s))
                val terms = dao.termsNow()
                val term = terms.firstOrNull { !s.isBefore(it.startDate) && !s.isAfter(it.endDate) } ?: terms.firstOrNull() ?: return false
                val affected = dao.occurrencesInRange(term.id, s, e).filter { it.status != AttendanceStatus.CANCELLED }
                val saved = if (affected.isEmpty()) "-" else affected.joinToString(",") { "${it.id}:${it.status.name}:${if (it.caughtUp) 1 else 0}" }
                val id = dao.insertOffPeriod(OffPeriod(termId = term.id, label = op.getString("label").ifBlank { "Day off" }, startDate = s, endDate = e, cancelled = saved))
                affected.map { it.id }.chunked(500).forEach { dao.cancelIds(it) }
                remember("tmp", id)
            }
            "off.del" -> {
                val p = dao.offPeriodsNow().firstOrNull { it.id == rid("id") } ?: return false
                dao.deleteOffPeriod(p.id)
                when {
                    p.cancelled.isBlank() -> dao.restoreRange(p.termId, p.startDate, p.endDate)
                    p.cancelled != "-" -> p.cancelled.split(",").forEach { entry ->
                        val parts = entry.split(":")
                        val o = dao.occurrence(parts[0].toLong())
                        if (o != null && o.status == AttendanceStatus.CANCELLED) {
                            dao.update(o.copy(status = AttendanceStatus.valueOf(parts[1]), caughtUp = parts.getOrNull(2) == "1"))
                        }
                    }
                }
            }

            // ---------- repeating classes ----------
            "meeting.add" -> {
                val course = dao.coursesNow().firstOrNull { it.id == rid("courseId") } ?: return false
                val start = LocalTime.parse(op.getString("start")); val end = LocalTime.parse(op.getString("end"))
                val from = LocalDate.parse(op.getString("from")); val to = LocalDate.parse(op.getString("to"))
                require(end.isAfter(start) && !to.isBefore(from))
                val m0 = Meeting(courseId = course.id, component = Component.valueOf(op.getString("component")), section = op.getString("section").trim(),
                    dayOfWeek = DayOfWeek.of(op.getInt("dow")), startTime = start, endTime = end, room = op.getString("room").trim(),
                    instructor = "", startDate = from, endDate = to)
                val m = m0.copy(id = dao.insertMeeting(m0))
                dao.insertOccurrences(generateOccurrences(m, course, LocalDateTime.now(), AttendanceStatus.UNCONFIRMED))
                // classes that fall inside days off you already set start out cancelled
                val offs = dao.offPeriodsNow().filter { it.termId == course.termId }
                if (offs.isNotEmpty()) {
                    val mine = dao.occurrencesInRange(course.termId, from, to).filter { it.meetingId == m.id }
                    mine.filter { o -> offs.any { !o.date.isBefore(it.startDate) && !o.date.isAfter(it.endDate) } }
                        .map { it.id }.chunked(500).forEach { dao.cancelIds(it) }
                }
                remember("tmp", m.id)
            }
            "meeting.times" -> {
                val m = dao.meeting(rid("id")) ?: return false
                val course = dao.coursesNow().firstOrNull { it.id == m.courseId } ?: return false
                val start = LocalTime.parse(op.getString("start")); val end = LocalTime.parse(op.getString("end"))
                require(end.isAfter(start))
                val room = op.getString("room").trim()
                dao.updateFuture(m.id, LocalDate.parse(op.getString("from")), start, end, room, "${course.code} - ${m.section} ${label(m.component)}")
                dao.updateMeeting(m.id, start, end, room)
            }
            "meeting.del" -> dao.deleteMeeting(rid("id"))
            else -> return false
        }
        return true
    }
}