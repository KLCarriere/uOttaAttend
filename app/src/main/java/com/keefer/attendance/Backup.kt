package com.keefer.attendance

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.room.withTransaction
import com.keefer.attendance.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.DayOfWeek
import java.time.LocalDateTime

/** Whole-calendar backup: every table + the settings, as one readable JSON file. */
object Backup {
    private const val FORMAT = 2

    private suspend fun build(ctx: Context, forSync: Boolean): JSONObject {
        val h = AppDatabase.get(ctx).historyDao()
        val root = JSONObject()
        root.put("app", "attendance"); root.put("format", FORMAT); root.put("savedAt", LocalDateTime.now().toString())
        root.put("settings", JSONObject()
            .put("delay", Prefs.delayMinutes(ctx)).put("zoom", Prefs.zoom(ctx).toDouble())
            .put("textScale", Prefs.textScale(ctx).toDouble()).put("theme", Prefs.themeFlow(ctx).value)
            .put("weekStart", Prefs.weekStart(ctx).value).put("hoursMode", Prefs.hoursMode(ctx)).put("sumH", Prefs.summaryTime(ctx).hour).put("sumM", Prefs.summaryTime(ctx).minute))
        root.put("terms", JSONArray(h.terms().map { JSONObject().put("id", it.id).put("name", it.name)
            .put("start", it.startDate.toString()).put("end", it.endDate.toString()) }))
        root.put("courses", JSONArray(h.courses().map { JSONObject().put("id", it.id).put("termId", it.termId)
            .put("code", it.code).put("title", it.title).put("color", it.colorArgb) }))
        root.put("missLimits", JSONArray(h.limits().map { JSONObject().put("id", it.id).put("courseId", it.courseId)
            .put("components", it.components).put("max", it.maxMisses) }))
        root.put("meetings", JSONArray(h.meetings().map { JSONObject().put("id", it.id).put("courseId", it.courseId)
            .put("component", it.component.name).put("section", it.section).put("dow", it.dayOfWeek.value)
            .put("start", it.startTime.toString()).put("end", it.endTime.toString()).put("room", it.room)
            .put("instructor", it.instructor).put("from", it.startDate.toString()).put("to", it.endDate.toString()) }))
        root.put("occurrences", JSONArray(h.occurrences().filter { !forSync || it.title != "TEST CLASS" }.map { JSONObject().put("id", it.id).put("courseId", it.courseId)
            .put("meetingId", it.meetingId ?: JSONObject.NULL).put("kind", it.kind.name).put("component", it.component.name)
            .put("title", it.title).put("date", it.date.toString()).put("start", it.startTime.toString())
            .put("end", it.endTime.toString()).put("room", it.room).put("status", it.status.name)
            .put("caughtUp", it.caughtUp).put("note", it.note).put("priority", it.priority).put("ignored", it.ignored) }))
        root.put("offPeriods", JSONArray(h.offPeriods().map { JSONObject().put("id", it.id).put("termId", it.termId)
            .put("label", it.label).put("start", it.startDate.toString()).put("end", it.endDate.toString())
            .put("cancelled", it.cancelled) }))
        return root
    }

    suspend fun export(ctx: Context, uri: Uri) = withContext(Dispatchers.IO) {
        val root = build(ctx, false)
        ctx.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(root.toString(1).toByteArray()) }
    }

    /** Compact copy of everything for the web (leaves out the debug TEST CLASS). */
    suspend fun snapshotJson(ctx: Context): String = withContext(Dispatchers.IO) { build(ctx, true).toString() }

    /** Replaces ALL current data with the file's. Throws (and changes nothing) if the file is not a valid backup. */
    suspend fun import(ctx: Context, uri: Uri) = withContext(Dispatchers.IO) {
        val text = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }
        val r = JSONObject(text)
        require(r.optString("app") == "attendance") { "Not an attendance backup file" }
        require(r.optInt("format") <= FORMAT) { "Backup is from a newer version of the app" }

        fun <T> list(key: String, f: (JSONObject) -> T): List<T> =
            r.getJSONArray(key).let { a -> (0 until a.length()).map { f(a.getJSONObject(it)) } }

        // Parse everything FIRST, so a bad file fails before anything is deleted.
        val terms = list("terms") { Term(it.getLong("id"), it.getString("name"), LocalDate.parse(it.getString("start")), LocalDate.parse(it.getString("end"))) }
        val courses = list("courses") { Course(it.getLong("id"), it.getLong("termId"), it.getString("code"), it.getString("title"), it.getInt("color")) }
        val meetings = list("meetings") {
            Meeting(it.getLong("id"), it.getLong("courseId"), Component.valueOf(it.getString("component")), it.getString("section"),
                DayOfWeek.of(it.getInt("dow")), LocalTime.parse(it.getString("start")), LocalTime.parse(it.getString("end")),
                it.getString("room"), it.getString("instructor"), LocalDate.parse(it.getString("from")), LocalDate.parse(it.getString("to")))
        }
        val occs = list("occurrences") {
            Occurrence(
                id = it.getLong("id"), courseId = it.getLong("courseId"),
                meetingId = if (it.isNull("meetingId")) null else it.getLong("meetingId"),
                kind = EventKind.valueOf(it.getString("kind")), component = Component.valueOf(it.getString("component")),
                title = it.getString("title"), date = LocalDate.parse(it.getString("date")),
                startTime = LocalTime.parse(it.getString("start")), endTime = LocalTime.parse(it.getString("end")),
                room = it.getString("room"), status = AttendanceStatus.valueOf(it.getString("status")),
                caughtUp = it.getBoolean("caughtUp"), note = it.getString("note"),
                priority = it.getInt("priority"), ignored = it.getBoolean("ignored")
            )
        }
        val limits = r.optJSONArray("missLimits")?.let { a ->   // absent in format-1 backups
            (0 until a.length()).map { i -> a.getJSONObject(i).let { MissLimit(it.getLong("id"), it.getLong("courseId"), it.getString("components"), it.getInt("max")) } }
        } ?: emptyList()
        val offs = list("offPeriods") { OffPeriod(it.getLong("id"), it.getLong("termId"), it.getString("label"), LocalDate.parse(it.getString("start")), LocalDate.parse(it.getString("end")), it.getString("cancelled")) }

        val db = AppDatabase.get(ctx)
        val h = db.historyDao()
        db.withTransaction {
            h.dropOccurrences(h.occurrences()); h.dropMeetings(h.meetings()); h.dropOffPeriods(h.offPeriods())
            h.dropLimits(h.limits()); h.dropCourses(h.courses()); h.dropTerms(h.terms())
            h.addTerms(terms); h.addCourses(courses); h.addLimits(limits); h.addMeetings(meetings); h.addOccurrences(occs); h.addOffPeriods(offs)
        }
        r.optJSONObject("settings")?.let { s ->
            Prefs.setDelayMinutes(ctx, s.optInt("delay", 0))
            Prefs.setZoom(ctx, s.optDouble("zoom", 1.2).toFloat())
            Prefs.setTextScale(ctx, s.optDouble("textScale", 1.0).toFloat())
            Prefs.setTheme(ctx, s.optInt("theme", 0))
            Prefs.setWeekStart(ctx, DayOfWeek.of(s.optInt("weekStart", 7)))
            Prefs.setHoursMode(ctx, s.optInt("hoursMode", 0))
            Prefs.setSummaryTime(ctx, LocalTime.of(s.optInt("sumH", 8), s.optInt("sumM", 0)))
        }
        History.clear()          // old undo steps refer to rows that no longer exist
        Scheduler.run(ctx)       // re-arm the class-end and summary alarms for the restored data
    }
}

/** Drop this into SettingsScreen: two buttons (save backup / restore backup) plus a confirmation. */
@Composable
fun BackupSection() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<Uri?>(null) }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            val msg = runCatching { Backup.export(ctx, uri) }.fold({ "Backup saved" }, { "Backup failed: ${it.message}" })
            Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) pending = uri }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { save.launch("attendance-backup-${LocalDate.now()}.json") }) { Text("Save backup of calendar") }
        OutlinedButton(onClick = { pick.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }) { Text("Restore from backup") }
    }

    pending?.let { uri ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Restore backup?") },
            text = { Text("This REPLACES everything currently in the app (classes, attendance, notes, settings) with the backup's contents. Undo history is cleared.") },
            confirmButton = {
                TextButton(onClick = {
                    pending = null
                    scope.launch {
                        val msg = runCatching { Backup.import(ctx, uri) }.fold({ "Backup restored" }, { "Restore failed (nothing changed): ${it.message}" })
                        Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                    }
                }) { Text("Replace everything") }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } }
        )
    }
}