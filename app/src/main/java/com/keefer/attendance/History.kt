package com.keefer.attendance

import android.content.Context
import android.widget.Toast
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import androidx.room.withTransaction
import com.keefer.attendance.data.AppDatabase
import com.keefer.attendance.data.Course
import com.keefer.attendance.data.Meeting
import com.keefer.attendance.data.MissLimit
import com.keefer.attendance.data.OffPeriod
import com.keefer.attendance.data.Occurrence
import com.keefer.attendance.data.Term
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Raw table access used only by undo / redo. */
@Dao
interface HistoryDao {
    @Query("SELECT * FROM terms") suspend fun terms(): List<Term>
    @Query("SELECT * FROM courses") suspend fun courses(): List<Course>
    @Query("SELECT * FROM meetings") suspend fun meetings(): List<Meeting>
    @Query("SELECT * FROM occurrences") suspend fun occurrences(): List<Occurrence>
    @Query("SELECT * FROM off_periods") suspend fun offPeriods(): List<OffPeriod>
    @Query("SELECT * FROM miss_limits") suspend fun limits(): List<MissLimit>

    @Insert suspend fun addTerms(l: List<Term>)
    @Insert suspend fun addCourses(l: List<Course>)
    @Insert suspend fun addMeetings(l: List<Meeting>)
    @Insert suspend fun addOccurrences(l: List<Occurrence>)
    @Insert suspend fun addOffPeriods(l: List<OffPeriod>)
    @Insert suspend fun addLimits(l: List<MissLimit>)

    @Update suspend fun setTerms(l: List<Term>)
    @Update suspend fun setCourses(l: List<Course>)
    @Update suspend fun setMeetings(l: List<Meeting>)
    @Update suspend fun setOccurrences(l: List<Occurrence>)
    @Update suspend fun setOffPeriods(l: List<OffPeriod>)
    @Update suspend fun setLimits(l: List<MissLimit>)

    @Delete suspend fun dropTerms(l: List<Term>)
    @Delete suspend fun dropCourses(l: List<Course>)
    @Delete suspend fun dropMeetings(l: List<Meeting>)
    @Delete suspend fun dropOccurrences(l: List<Occurrence>)
    @Delete suspend fun dropOffPeriods(l: List<OffPeriod>)
    @Delete suspend fun dropLimits(l: List<MissLimit>)
}

/** What one action changed in one table: rows it added, rows it removed, and rows it edited (before to after). */
private class Delta<T>(val added: List<T>, val removed: List<T>, val changed: List<Pair<T, T>>) {
    val isEmpty get() = added.isEmpty() && removed.isEmpty() && changed.isEmpty()
}

private fun <T> delta(before: List<T>, after: List<T>, id: (T) -> Long): Delta<T> {
    val b = before.associateBy(id)
    val a = after.associateBy(id)
    return Delta(
        added = a.filterKeys { it !in b }.values.toList(),
        removed = b.filterKeys { it !in a }.values.toList(),
        changed = a.mapNotNull { (k, v) -> b[k]?.takeIf { it != v }?.let { it to v } }
    )
}

private class Change(
    val label: String,
    val terms: Delta<Term>, val courses: Delta<Course>, val meetings: Delta<Meeting>,
    val occurrences: Delta<Occurrence>, val offs: Delta<OffPeriod>, val limits: Delta<MissLimit>
) {
    val isEmpty get() = terms.isEmpty && courses.isEmpty && meetings.isEmpty && occurrences.isEmpty && offs.isEmpty && limits.isEmpty
}

/**
 * Undo / redo for the last 5 actions. Each action is wrapped in History.record: it compares the database
 * before and after, and keeps only the rows that changed. Undo puts exactly those rows back, so anything
 * else that changed in between (like a notification answer) is left alone. Kept in memory: closing the app clears it.
 */
object History {
    private const val MAX = 5
    private val mutex = Mutex()
    private val undoStack = ArrayDeque<Change>()
    private val redoStack = ArrayDeque<Change>()
    val undoLabel = MutableStateFlow<String?>(null)
    val redoLabel = MutableStateFlow<String?>(null)

    private fun publish() {
        undoLabel.value = undoStack.lastOrNull()?.label
        redoLabel.value = redoStack.lastOrNull()?.label
    }

    fun clear() { undoStack.clear(); redoStack.clear(); publish() }

    /** Run an action that changes the database, and remember it so it can be undone. */
    suspend fun record(ctx: Context, label: String, block: suspend () -> Unit) {
        val h = AppDatabase.get(ctx).historyDao()
        mutex.withLock {
            val bT = h.terms(); val bC = h.courses(); val bM = h.meetings(); val bO = h.occurrences(); val bF = h.offPeriods(); val bL = h.limits()
            block()
            val change = Change(
                label,
                delta(bT, h.terms()) { it.id }, delta(bC, h.courses()) { it.id }, delta(bM, h.meetings()) { it.id },
                delta(bO, h.occurrences()) { it.id }, delta(bF, h.offPeriods()) { it.id }, delta(bL, h.limits()) { it.id }
            )
            if (!change.isEmpty) {
                undoStack.addLast(change)
                while (undoStack.size > MAX) undoStack.removeFirst()
                redoStack.clear()
                publish()
            }
        }
    }

    suspend fun undo(ctx: Context): String? = step(ctx, forward = false)
    suspend fun redo(ctx: Context): String? = step(ctx, forward = true)

    private suspend fun step(ctx: Context, forward: Boolean): String? {
        val db = AppDatabase.get(ctx)
        val label = mutex.withLock {
            val from = if (forward) redoStack else undoStack
            val to = if (forward) undoStack else redoStack
            val c = from.removeLastOrNull() ?: return@withLock null
            try {
                db.withTransaction { applyChange(db.historyDao(), c, forward) }
                to.addLast(c)
                publish()
                c.label
            } catch (e: Exception) {
                undoStack.clear(); redoStack.clear(); publish()   // something changed underneath us: start fresh
                null
            }
        }
        if (label != null) Scheduler.run(ctx)   // keep the alarms in step
        return label
    }

    private suspend fun applyChange(h: HistoryDao, c: Change, forward: Boolean) {
        fun <T> del(d: Delta<T>) = if (forward) d.removed else d.added
        fun <T> ins(d: Delta<T>) = if (forward) d.added else d.removed
        fun <T> upd(d: Delta<T>) = d.changed.map { if (forward) it.second else it.first }
        // delete children first, insert parents first, then edit
        h.dropOccurrences(del(c.occurrences)); h.dropOffPeriods(del(c.offs)); h.dropMeetings(del(c.meetings)); h.dropLimits(del(c.limits))
        h.dropCourses(del(c.courses)); h.dropTerms(del(c.terms))
        h.addTerms(ins(c.terms)); h.addCourses(ins(c.courses)); h.addLimits(ins(c.limits)); h.addMeetings(ins(c.meetings))
        h.addOccurrences(ins(c.occurrences)); h.addOffPeriods(ins(c.offs))
        h.setTerms(upd(c.terms)); h.setCourses(upd(c.courses)); h.setMeetings(upd(c.meetings))
        h.setOccurrences(upd(c.occurrences)); h.setOffPeriods(upd(c.offs)); h.setLimits(upd(c.limits))
    }
}

/** ↶ Undo and ↷ Redo buttons. `compact` shows just the arrows (for tight headers). */
@Composable
fun UndoRedoButtons(compact: Boolean = false) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val u by History.undoLabel.collectAsState()
    val r by History.redoLabel.collectAsState()
    TextButton(enabled = u != null, onClick = {
        scope.launch { History.undo(ctx)?.let { Toast.makeText(ctx, "Undid: $it", Toast.LENGTH_SHORT).show() } }
    }) { Text(if (compact) "↶" else "↶ Undo") }
    TextButton(enabled = r != null, onClick = {
        scope.launch { History.redo(ctx)?.let { Toast.makeText(ctx, "Redid: $it", Toast.LENGTH_SHORT).show() } }
    }) { Text(if (compact) "↷" else "↷ Redo") }
}