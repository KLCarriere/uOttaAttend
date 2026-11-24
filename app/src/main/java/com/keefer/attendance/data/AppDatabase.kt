package com.keefer.attendance.data

import android.content.Context
import androidx.room.*
import kotlinx.coroutines.flow.Flow
import java.time.LocalDate

/** Result row for "missed count per course" on the missed list. */
data class MissedCount(val courseId: Long, val missed: Int)

@Dao
interface AttendanceDao {

    // ---- inserts ----
    @Insert suspend fun insertTerm(t: Term): Long
    @Insert suspend fun insertCourse(c: Course): Long
    @Insert suspend fun insertMeeting(m: Meeting): Long
    @Insert suspend fun insertOccurrences(list: List<Occurrence>)
    @Insert suspend fun insertOffPeriod(o: OffPeriod): Long

    // ---- terms / courses ----
    @Query("SELECT * FROM terms ORDER BY startDate DESC")
    fun terms(): Flow<List<Term>>

    @Query("SELECT * FROM courses WHERE termId = :termId ORDER BY code")
    fun courses(termId: Long): Flow<List<Course>>

    @Query("SELECT * FROM meetings WHERE courseId IN (SELECT id FROM courses WHERE termId = :termId)")
    suspend fun meetingsForTerm(termId: Long): List<Meeting>

    // ---- calendar (Day / Week / Month all use this with different ranges) ----
    @Query("""SELECT * FROM occurrences
              WHERE date BETWEEN :from AND :to
              ORDER BY date, startTime""")
    fun occurrencesBetween(from: LocalDate, to: LocalDate): Flow<List<Occurrence>>

    // ---- attendance actions ----
    @Query("UPDATE occurrences SET status = :status, caughtUp = 0 WHERE id = :id")
    suspend fun setStatus(id: Long, status: AttendanceStatus)

    @Query("UPDATE occurrences SET caughtUp = :done WHERE id = :id")
    suspend fun setCaughtUp(id: Long, done: Boolean)

    @Query("UPDATE occurrences SET note = :note WHERE id = :id")
    suspend fun setNote(id: Long, note: String)

    @Query("SELECT * FROM occurrences WHERE id = :id")
    suspend fun occurrence(id: Long): Occurrence?

    // ---- lists ----
    @Query("SELECT * FROM occurrences WHERE status = 'UNCONFIRMED' ORDER BY date, startTime")
    fun unconfirmed(): Flow<List<Occurrence>>

    @Query("""SELECT * FROM occurrences
              WHERE status = 'MISSED' AND caughtUp = 0
              ORDER BY courseId, date, startTime""")
    fun missedToCatchUp(): Flow<List<Occurrence>>

    @Query("""SELECT courseId, COUNT(*) AS missed FROM occurrences
              WHERE status = 'MISSED' AND caughtUp = 0
              GROUP BY courseId""")
    fun missedCounts(): Flow<List<MissedCount>>

    // ---- cancelling ----
    /** Reading week / holidays: cancel every non-attended class in the range for a term. */
    @Query("""UPDATE occurrences SET status = 'CANCELLED'
              WHERE date BETWEEN :from AND :to
              AND courseId IN (SELECT id FROM courses WHERE termId = :termId)""")
    suspend fun cancelRange(termId: Long, from: LocalDate, to: LocalDate)
}

@Database(
    entities = [Term::class, Course::class, Meeting::class, Occurrence::class, OffPeriod::class],
    version = 1,
    exportSchema = false
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun dao(): AttendanceDao

    companion object {
        @Volatile private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext, AppDatabase::class.java, "attendance.db"
                ).build().also { instance = it }
            }
    }
}
